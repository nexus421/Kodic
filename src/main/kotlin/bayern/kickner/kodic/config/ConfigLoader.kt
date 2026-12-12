package bayern.kickner.kodic.config

import kotlinx.serialization.json.Json
import bayern.kickner.kodic.ResultOf2
import java.io.File
import java.net.URI

/** Shorter client secrets are guessable. */
private const val MIN_SECRET_LENGTH = 32

private val clientIdPattern = "[A-Za-z0-9._-]{1,64}".toRegex()

private val groupPattern = "[a-z0-9._-]{1,40}".toRegex()

private val loopbackHosts = setOf("localhost", "127.0.0.1", "::1", "[::1]")

/**
 * Loads and validates the configuration file at [path].
 *
 * Unknown keys are errors, so a typo cannot silently fall back to a default. Every validation issue is collected
 * into one message, so a broken config needs only one restart to fix. Secrets never appear in the message.
 *
 * @return the config, or a human-readable failure message.
 */
fun loadConfig(path: String): ResultOf2<AppConfig, String> {
    val file = File(path)
    if (file.exists().not()) return ResultOf2.Failure("Config file not found: ${file.absolutePath}")

    val text = runCatching { file.readText() }
        .getOrElse { return ResultOf2.Failure("Config file ${file.absolutePath} could not be read: ${it.message}") }
    return parseConfig(text, file.absolutePath)
}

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

    config.clients.forEachIndexed { index, client -> issues += validateClient("clients[$index] ('${client.id}')", client) }
    val duplicateIds = config.clients.groupBy { it.id }.filterValues { it.size > 1 }.keys
    duplicateIds.forEach { issues += "client id '$it' is not unique" }

    config.webhook?.let { webhook ->
        val validUrl = runCatching { URI(webhook.url) }.getOrNull()?.scheme in setOf("http", "https")
        if (validUrl.not()) issues += "webhook.url must be an http or https URL"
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
    return issues
}

private fun validateClient(owner: String, client: ClientConfig): List<String> {
    val issues = mutableListOf<String>()
    fun report(message: String) = issues.add("$owner: $message")

    if (client.id.matches(clientIdPattern).not()) report("id must be 1 to 64 characters of letters, digits, '.', '_' or '-'")
    if (client.name.isBlank()) report("name must not be blank")
    val secret = client.secret
    if (secret != null && secret.length < MIN_SECRET_LENGTH) report("secret must be at least $MIN_SECRET_LENGTH characters long")
    if (client.pkce.not() && secret == null) report("pkce can only be switched off for a client with secret")
    client.allowedGroups.filterNot { it.matches(groupPattern) }.forEach { report("allowed group '$it' must be 1 to 40 characters of a-z, 0-9, '.', '_' or '-'") }
    if (client.redirectUris.isEmpty()) report("redirectUris must not be empty")
    client.redirectUris.forEach { uri -> redirectUriProblem(uri)?.let { report("redirect URI '$uri' $it") } }
    client.postLogoutRedirectUris.forEach { uri -> redirectUriProblem(uri)?.let { report("post logout redirect URI '$uri' $it") } }

    return issues
}

/**
 * Checks one redirect URI. https everywhere, http only for loopback (native apps and local development), any
 * other scheme is a custom scheme of a native app and allowed. Fragments are forbidden by RFC 6749.
 */
private fun redirectUriProblem(value: String): String? {
    val uri = runCatching { URI(value) }.getOrNull() ?: return "is not a valid URI"
    val scheme = uri.scheme ?: return "must be absolute"
    if (uri.rawFragment != null) return "must not contain a fragment"
    if (scheme == "http" && isLoopback(uri.host ?: "").not()) return "must use https (http is only allowed for localhost)"
    return null
}
