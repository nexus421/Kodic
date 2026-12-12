package bayern.kickner.kodic.config

import kotlinx.serialization.Serializable
import java.net.URI
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/**
 * The whole configuration, read once at startup from `config.json`. Unknown keys are errors.
 *
 * @property issuer Public base URL such as `https://auth.example.com`, without path. RP ID and origin of the
 * passkeys derive from it, so changing it later makes every registered passkey unusable.
 * @property host Bind address. Defaults to loopback, TLS is the reverse proxy's job.
 * @property dataDir Folder for `kodic.db` and `signing-key.json`.
 * @property rpName Name the browser shows in the passkey dialog.
 * @property sessionLifetimeHours Absolute lifetime of a Kodic session, 1 to [MAX_SESSION_LIFETIME_HOURS] hours.
 * @property trustForwardedHeaders Take the client address from `X-Forwarded-For` (last entry), for logs and rate limits.
 * @property clients The relying parties. They live only here, there is no client management in the UI.
 * @property webhook Optional KNot target for notifications.
 */
@Serializable
data class AppConfig(
    val issuer: String,
    val host: String = "127.0.0.1",
    val port: Int = 8090,
    val dataDir: String = "data",
    val rpName: String = "Kodic",
    val sessionLifetimeHours: Int = DEFAULT_SESSION_LIFETIME_HOURS,
    val trustForwardedHeaders: Boolean = true,
    val clients: List<ClientConfig> = emptyList(),
    val webhook: WebhookConfig? = null
) {
    /** The WebAuthn relying party ID: the host of [issuer]. */
    val rpId: String get() = URI(issuer).host

    /** The only origin allowed for passkeys and form posts: [issuer] itself, which has no path. */
    val origin: String get() = issuer

    /** Lifetime of a Kodic session. */
    val sessionLifetime: Duration get() = sessionLifetimeHours.hours

    /** Lifetime of an access token, fixed. */
    val accessTokenLifetime: Duration get() = ACCESS_TOKEN_LIFETIME

    /** Lifetime of an ID token, fixed. */
    val idTokenLifetime: Duration get() = ID_TOKEN_LIFETIME

    /** Lifetime of an invite or passkey link, fixed. */
    val inviteLifetime: Duration get() = INVITE_LIFETIME

    /** Lifetime of an invite or passkey link in hours, for messages. */
    val inviteLifetimeHours: Long get() = INVITE_LIFETIME.inWholeHours

    /** Attempts per minute and client address on login, invite and token endpoints, fixed. */
    val rateLimitPerMinute: Int get() = RATE_LIMIT_PER_MINUTE
}

/** Default lifetime of a Kodic session: a passkey once a day. */
const val DEFAULT_SESSION_LIFETIME_HOURS = 12

/** Longest allowed session. Longer sessions keep a stolen cookie useful for too long. */
const val MAX_SESSION_LIFETIME_HOURS = 24

/** Access tokens are only used for `/userinfo`, an hour is plenty. */
val ACCESS_TOKEN_LIFETIME: Duration = 60.minutes

/** ID tokens are checked once at login. */
val ID_TOKEN_LIFETIME: Duration = 60.minutes

/** Invites and passkey links. */
val INVITE_LIFETIME: Duration = 24.hours

/** Login, invite and token attempts per minute and client address. */
const val RATE_LIMIT_PER_MINUTE = 20

/**
 * One OpenID Connect client.
 *
 * @property id The `client_id`.
 * @property name Shown on the admin page.
 * @property secret `null` makes the client public (PKCE only, e.g. a native app). Otherwise at least 32 characters,
 * sent with `client_secret_basic` or `client_secret_post`.
 * @property pkce Require PKCE (`S256`). Only a client with [secret] may switch it off, for apps that cannot do PKCE.
 * A challenge that such a client sends anyway is still checked.
 * @property allowedGroups Empty: every user may sign in. Otherwise only members of at least one of these groups.
 * @property redirectUris Compared character by character, no wildcards.
 * @property postLogoutRedirectUris Allowed targets after RP-initiated logout.
 */
@Serializable
data class ClientConfig(
    val id: String,
    val name: String,
    val secret: String? = null,
    val pkce: Boolean = true,
    val allowedGroups: List<String> = emptyList(),
    val redirectUris: List<String>,
    val postLogoutRedirectUris: List<String> = emptyList()
) {
    /** True for a client without secret. */
    val isPublic: Boolean get() = secret == null

    /** True when a user with [groups] may sign in to this client. */
    fun admits(groups: Set<String>): Boolean = allowedGroups.isEmpty() || allowedGroups.any { it in groups }
}

/**
 * KNot target for notifications.
 *
 * @property url Full URL of KNot's `/hook` endpoint.
 * @property apiKey Sent as `X-API-Key`. Never logged.
 * @property failedLoginWindowMinutes Failed logins are collected and reported at most once per window.
 */
@Serializable
data class WebhookConfig(
    val url: String,
    val apiKey: String,
    val failedLoginWindowMinutes: Int = 15
) {
    /** The collection window for failed logins. */
    val failedLoginWindow: Duration get() = failedLoginWindowMinutes.minutes
}
