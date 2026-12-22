package bayern.kickner.kodic.web

import bayern.kickner.kodic.audit.AuditLog
import bayern.kickner.kodic.config.AppConfig
import bayern.kickner.kodic.notify.FailedLoginAggregator
import bayern.kickner.kodic.notify.WebhookNotifier
import bayern.kickner.kodic.oidc.AccessTokenRepository
import bayern.kickner.kodic.oidc.AuthorizationService
import bayern.kickner.kodic.oidc.ClientHintRepository
import bayern.kickner.kodic.oidc.ClientRepository
import bayern.kickner.kodic.oidc.SigningKeys
import bayern.kickner.kodic.oidc.TokenService
import bayern.kickner.kodic.passkey.PasskeyRepository
import bayern.kickner.kodic.passkey.PasskeyService
import bayern.kickner.kodic.session.ActiveSession
import bayern.kickner.kodic.session.Confirmations
import bayern.kickner.kodic.session.SessionService
import bayern.kickner.kodic.user.InviteService
import bayern.kickner.kodic.user.UserRepository
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.isSuccess
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.hooks.CallFailed
import io.ktor.server.application.hooks.ResponseBodyReadyForSend
import io.ktor.server.application.install
import io.ktor.server.http.content.staticResources
import io.ktor.server.plugins.bodylimit.RequestBodyLimit
import io.ktor.server.request.path
import io.ktor.server.response.header
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.util.AttributeKey
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.net.URI

/** Passkey responses are a few kilobytes. Anything bigger is a mistake or an attempt to exhaust memory. */
private const val MAX_BODY_BYTES = 64L * 1024

/** Strict by default: only own scripts, styles and form targets, no framing. */
private fun contentSecurityPolicy(formTarget: String?) =
    "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; frame-ancestors 'none'; " +
        "form-action 'self'${formTarget?.let { " $it" }.orEmpty()}; base-uri 'none'"

/** An extra origin or scheme a page's form may end up at, see [allowFormTarget]. */
private val FormTarget = AttributeKey<String>("FormTarget")

/**
 * Lets the forms of this page lead to the origin of [url]. Browsers apply `form-action` to the redirect after a form
 * post as well, so the logout page needs the registered target of the app. For a native app's own scheme the scheme
 * alone is allowed, Chrome does not match such an address with a host.
 */
fun ApplicationCall.allowFormTarget(url: String) {
    val uri = runCatching { URI(url) }.getOrNull() ?: return
    val scheme = uri.scheme?.lowercase() ?: return
    val target = if (scheme != "http" && scheme != "https") "$scheme:"
    else "$scheme://${uri.host ?: return}${if (uri.port == -1) "" else ":${uri.port}"}"
    attributes.put(FormTarget, target)
}

/** Everything the routes need, wired once in `Main.kt`. */
class Services(
    val config: AppConfig,
    val db: Database,
    val users: UserRepository,
    val invites: InviteService,
    val passkeys: PasskeyRepository,
    val passkeyService: PasskeyService,
    val sessions: SessionService,
    val clients: ClientRepository,
    val clientHints: ClientHintRepository,
    val authorization: AuthorizationService,
    val tokens: TokenService,
    val accessTokens: AccessTokenRepository,
    val keys: SigningKeys,
    val audit: AuditLog,
    val notifier: WebhookNotifier,
    val failedLogins: FailedLoginAggregator,
    val rateLimiter: RateLimiter,
    val clock: () -> Long = System::currentTimeMillis,
    val confirmations: Confirmations = Confirmations(clock)
) {
    /** Handles the actions of the account page. */
    val accountController = AccountController(this)

    /** Handles the actions of the admin area. */
    val adminController = AdminController(this)

    /** Handles the app management of the admin area. */
    val appController = AppController(this)

    /**
     * Every group name in use: groups of users, of open invites and of apps. Forms offer these as a choice, so a
     * typo cannot create a group nobody is in.
     */
    fun knownGroups(): List<String> =
        (users.list().flatMap { it.groups } + invites.openInvites().flatMap { it.profile.groups } + clients.all().flatMap { it.allowedGroups }).toSortedSet().toList()

    /** The Kodic session of [call], `null` when not logged in. */
    fun sessionOf(call: ApplicationCall): ActiveSession? = sessions.resolve(call.sessionCookie)

    /** The client address of [call], see [clientAddress]. */
    fun addressOf(call: ApplicationCall): String = call.clientAddress()

    /** Counts an attempt of [call] at [endpoint] and tells whether it is still within the rate limit. */
    fun allow(call: ApplicationCall, endpoint: String): Boolean = rateLimiter.tryAcquire("$endpoint|${addressOf(call)}")

    /** True when the database answers. */
    fun healthy(): Boolean = runCatching { transaction(db) { exec("SELECT 1") { it.next() } } == true }.getOrDefault(false)
}

/**
 * Security headers on every answer. Dynamic pages are never cached, they may carry personal data or codes. Static
 * files are cached for an hour, but only a successful answer, so a failed read cannot stick in a browser or proxy.
 * `Referrer-Policy: same-origin`, not `no-referrer`: with `no-referrer` browsers send `Origin: null` on form posts,
 * and the origin check would reject every form.
 */
private val SecurityHeaders = createApplicationPlugin("SecurityHeaders") {
    onCallRespond { call ->
        call.response.header("Content-Security-Policy", contentSecurityPolicy(call.attributes.getOrNull(FormTarget)))
    }
    onCall { call ->
        call.response.header("Referrer-Policy", "same-origin")
        call.response.header("X-Content-Type-Options", "nosniff")
        call.response.header("X-Frame-Options", "DENY")
    }
    // Set once the status is known: an error answer for a static file must not stay in a cache for an hour
    on(ResponseBodyReadyForSend) { call, content ->
        val static = call.request.path().startsWith("/static/")
        val status = content.status ?: call.response.status() ?: HttpStatusCode.OK
        call.response.header(HttpHeaders.CacheControl, if (static && status.isSuccess()) "public, max-age=3600" else "no-store")
    }
    // Ktor's own answer to an uncaught exception shows its text and skips the hook above
    on(CallFailed) { call, cause -> call.respondFailure(cause) }
}

/** The Ktor module. Kept apart from the server setup so route tests can host it. */
fun Application.kodic(services: Services) {
    install(RequestBodyLimit) {
        bodyLimit { MAX_BODY_BYTES }
    }
    install(SecurityHeaders)
    routing {
        staticResources("/static", "static")
        get("/") { call.respondRedirect("/account") }
        // For monitoring: 200 when the database answers, no details
        get("/healthz") {
            if (services.healthy()) call.respondText("ok", ContentType.Text.Plain)
            else call.respondText("database unavailable", ContentType.Text.Plain, HttpStatusCode.ServiceUnavailable)
        }
        oidcRoutes(services)
        loginRoutes(services)
        inviteRoutes(services)
        accountRoutes(services)
        adminRoutes(services)
        appRoutes(services)
    }
}
