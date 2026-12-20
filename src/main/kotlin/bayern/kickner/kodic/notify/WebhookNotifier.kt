package bayern.kickner.kodic.notify

import bayern.kickner.kodic.config.WebhookConfig
import bayern.kickner.klogger.infoLog
import bayern.kickner.klogger.warnLog
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.plugins.HttpRequestRetry
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.time.Duration

/** The one timestamp format for everything Kodic prints, e.g. `19.09.2026 18:40:12 CEST`. */
val timestampFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm:ss z", Locale.ENGLISH)

/** Formats Unix milliseconds with [timestampFormat] in [zone], by default the host's. */
fun formatTimestamp(millis: Long, zone: ZoneId = ZoneId.systemDefault()): String = Instant.ofEpochMilli(millis).atZone(zone).format(timestampFormat)

/** Attempts per webhook: the first one plus this many retries. */
const val WEBHOOK_RETRIES = 3

/**
 * The HTTP client settings for webhooks: a timeout, and up to [WEBHOOK_RETRIES] retries with exponential pause on
 * server errors and network failures (Ktor's `HttpRequestRetry`).
 */
fun HttpClientConfig<*>.webhookDefaults() {
    install(HttpTimeout) { requestTimeoutMillis = 10_000 }
    install(HttpRequestRetry) {
        retryOnServerErrors(maxRetries = WEBHOOK_RETRIES)
        retryOnException(maxRetries = WEBHOOK_RETRIES, retryOnTimeout = true)
        exponentialDelay()
    }
}

/**
 * Something the admin should hear about. Messages name users and times, never links, tokens or codes: a
 * mailbox is not a safe place for credentials.
 */
sealed class KodicEvent(val subject: String, val body: String) {
    /** An account was created by redeeming an invite. */
    class UserCreated(username: String) : KodicEvent("User created", "The account '$username' was created with its first passkey.")
    /** An admin deleted an account. */
    class UserDeleted(username: String, by: String) : KodicEvent("User deleted", "The account '$username' was deleted by '$by'.")
    /** An admin disabled an account. */
    class UserDisabled(username: String, by: String) : KodicEvent("User disabled", "The account '$username' was disabled by '$by'.")
    /** An admin granted or removed the admin role. */
    class AdminRoleChanged(username: String, isAdmin: Boolean, by: String) :
        KodicEvent(
            if (isAdmin) "Admin role granted" else "Admin role removed",
            if (isAdmin) "'$by' made '$username' an admin." else "'$by' removed the admin role from '$username'."
        )
    /** A passkey was added to an account. */
    class PasskeyAdded(username: String, label: String) : KodicEvent("Passkey added", "A passkey '$label' was added to the account '$username'.")
    /** A passkey was removed from an account. */
    class PasskeyRemoved(username: String, label: String) : KodicEvent("Passkey removed", "The passkey '$label' was removed from the account '$username'.")
    /** An admin created a passkey link. */
    class AddPasskeyLinkCreated(username: String, by: String) :
        KodicEvent("Passkey link created", "'$by' created a link that adds a passkey to the account '$username'.")
    /** `recover` created a passkey link on the command line. */
    class RecoveryLinkCreated(username: String) :
        KodicEvent("Recovery link created", "A passkey link for the account '$username' was created on the command line and written to the log.")
    /** Failed logins of one window, bundled. */
    class FailedLogins(count: Int, addresses: Set<String>, window: Duration) :
        KodicEvent("Failed logins", "$count failed passkey login(s) in the last $window from: ${addresses.joinToString()}.")
    /** The first signing key was created. */
    class SigningKeyCreated : KodicEvent("New signing key", "Kodic created its first signing key.")
    /** A new signing key was published. */
    class SigningKeyRotated(kid: String, activeFrom: Long) :
        KodicEvent("Signing key rotated", "A new signing key '$kid' was created. It signs from ${formatTimestamp(activeFrom)} on.")
    /** An admin added an app. */
    class AppCreated(name: String, by: String, redirectUris: List<String>) :
        KodicEvent("App added", "'$by' added the app '$name' with the redirect URI(s) ${redirectUris.joinToString()}.")
    /** An admin changed an app. */
    class AppChanged(name: String, by: String, redirectUris: List<String>) :
        KodicEvent("App changed", "'$by' changed the app '$name'. Redirect URI(s) now: ${redirectUris.joinToString()}.")
    /** An admin renewed an app's secret. */
    class AppSecretRenewed(name: String, by: String) : KodicEvent("App secret renewed", "'$by' created a new client secret for the app '$name'.")
    /** An admin deleted an app. */
    class AppDeleted(name: String, by: String) : KodicEvent("App deleted", "'$by' deleted the app '$name'.")
    /** The first start wrote the setup link for the first admin. */
    class AdminSetupLinkCreated : KodicEvent("Setup link created", "Kodic has no users and wrote a setup link for the first admin to its log.")
}

/**
 * Sends [KodicEvent]s to KNot (`POST` with `X-API-Key` and `{"subject", "body"}`). Fire and forget: delivery runs in
 * [scope], retries come from the client ([webhookDefaults]), a failure is logged and never reaches the caller.
 *
 * @param config `null` switches notifications off.
 */
class WebhookNotifier(
    private val config: WebhookConfig?,
    private val httpClient: HttpClient,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis
) {

    /** Queues [event] for delivery. Returns at once, the job is only for callers that must wait (command line). */
    fun send(event: KodicEvent): Job? {
        val target = config ?: return null
        val payload = buildJsonObject {
            put("subject", "Kodic: ${event.subject}")
            put("body", "${event.body}\n\nTime: ${formatTimestamp(clock())}")
        }.toString()

        return scope.launch {
            val delivered = runCatching {
                httpClient.post(target.url) {
                    header("X-API-Key", target.apiKey)
                    contentType(ContentType.Application.Json)
                    setBody(payload)
                }.status.isSuccess()
            }.onFailure { if (it is CancellationException) currentCoroutineContext().ensureActive() }.getOrDefault(false)

            if (delivered) this@WebhookNotifier.infoLog { "Webhook '${event.subject}' delivered" }
            else this@WebhookNotifier.warnLog { "Webhook '${event.subject}' could not be delivered to the configured URL, giving up" }
        }
    }
}
