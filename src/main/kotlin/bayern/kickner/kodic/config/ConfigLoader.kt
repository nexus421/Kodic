package bayern.kickner.kodic.config

import kotlinx.serialization.json.Json
import bayern.kickner.kodic.ResultOf2
import java.io.File
import java.io.InputStream
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.net.URI

private val loopbackHosts = setOf("localhost", "127.0.0.1", "::1", "[::1]")

/** The `config=` value that reads the config from standard input, as systemd's `StandardInput=file:` hands it over. */
const val CONFIG_FROM_STDIN = "-"

/**
 * Loads and validates the configuration file at [path], or reads it from [stdin] when [path] is [CONFIG_FROM_STDIN].
 *
 * Unknown keys are errors, so a typo cannot silently fall back to a default. Every validation issue is collected
 * into one message, so a broken config needs only one restart to fix. Secrets never appear in the message.
 *
 * @return the config, or a human-readable failure message.
 */
fun loadConfig(path: String, stdin: InputStream = System.`in`): ResultOf2<AppConfig, String> {
    val source = configSource(path)
    val text = runCatching { if (path == CONFIG_FROM_STDIN) stdin.readBytes().decodeToString() else Files.readString(Path.of(path)) }
        .getOrElse {
            return ResultOf2.Failure(
                when (it) {
                    is NoSuchFileException -> "Config file not found: $source"
                    is AccessDeniedException -> "Config file $source is not readable for this user"
                    else -> "Config $source could not be read: ${it.message}"
                }
            )
        }
    if (path == CONFIG_FROM_STDIN && text.isBlank()) return ResultOf2.Failure("Config $source is empty")
    return parseConfig(text, source)
}

/** How messages name the config at [path]: its absolute path, or `on standard input` for [CONFIG_FROM_STDIN]. */
fun configSource(path: String): String = if (path == CONFIG_FROM_STDIN) "on standard input" else File(path).absolutePath

/** Parses and validates config [text]. [source] names the origin in messages. */
fun parseConfig(text: String, source: String): ResultOf2<AppConfig, String> {
    val config = runCatching { Json.decodeFromString<AppConfig>(text) }
        .getOrElse { return ResultOf2.Failure("Config $source could not be parsed: ${sanitize(it.message)}") }

    val issues = validate(config)
    if (issues.isNotEmpty()) return ResultOf2.Failure("Config $source is invalid:\n" + issues.joinToString("\n") { "- $it" })

    return ResultOf2.Success(config)
}

/** True when [host] is a loopback name or address. */
fun isLoopback(host: String): Boolean = host in loopbackHosts

/**
 * Keeps only the first line of a kotlinx.serialization message: the following lines are either a developer hint or
 * the offending document, which holds secrets.
 */
private fun sanitize(message: String?): String =
    message?.substringBefore("JSON input")?.lineSequence()?.first()?.trim()?.ifEmpty { null } ?: "unknown error"

/** Returns every problem of [config], empty when it is valid. */
internal fun validate(config: AppConfig): List<String> {
    val issues = mutableListOf<String>()

    issues += validateIssuer(config.issuer)
    if (config.host.isBlank()) issues += "host must not be blank"
    if (config.port !in 1..65535) issues += "port must be between 1 and 65535"
    if (config.dataDir.isBlank()) issues += "dataDir must not be blank"
    if (config.rpName.isBlank()) issues += "rpName must not be blank"
    if (config.sessionLifetimeHours !in 1..MAX_SESSION_LIFETIME_HOURS) issues += "sessionLifetimeHours must be between 1 and $MAX_SESSION_LIFETIME_HOURS"

    config.webhook?.let { webhook ->
        val url = runCatching { URI(webhook.url) }.getOrNull()
        if (url?.scheme !in setOf("http", "https")) issues += "webhook.url must be an http or https URL"
        // The API key travels in a header, plain http only where it never leaves the machine
        else if (url?.scheme == "http" && isLoopback(url.host ?: "").not()) issues += "webhook.url must use https (http is only allowed for localhost)"
        if (webhook.apiKey.isBlank()) issues += "webhook.apiKey must not be blank"
        if (webhook.failedLoginWindowMinutes < 1) issues += "webhook.failedLoginWindowMinutes must be at least 1"
    }

    return issues
}

private fun validateIssuer(issuer: String): List<String> {
    val uri = runCatching { URI(issuer) }.getOrNull() ?: return listOf("issuer is not a valid URL")
    val issues = mutableListOf<String>()
    val host = uri.host
    if (host == null) return listOf("issuer must be an absolute URL with host")

    val secure = uri.scheme == "https" || (uri.scheme == "http" && isLoopback(host))
    if (secure.not()) issues += "issuer must use https (http is only allowed for localhost)"
    if (uri.rawPath.isNullOrEmpty().not()) issues += "issuer must not have a path, not even a trailing slash"
    if (uri.rawQuery != null || uri.rawFragment != null) issues += "issuer must not have a query or fragment"
    if (uri.rawUserInfo != null) issues += "issuer must not contain user info"
    // Browsers send Origin with a lowercase host and without the default port, the origin check compares exactly
    if (host != host.lowercase()) issues += "issuer host must be lowercase"
    if ((uri.scheme == "https" && uri.port == 443) || (uri.scheme == "http" && uri.port == 80)) issues += "issuer must not name the default port"
    return issues
}
