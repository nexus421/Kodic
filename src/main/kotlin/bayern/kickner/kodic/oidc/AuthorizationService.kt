package bayern.kickner.kodic.oidc

import bayern.kickner.kodic.session.ActiveSession
import bayern.kickner.kodic.user.User
import java.net.URLEncoder
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Scopes Kodic knows. Others are dropped silently, as OIDC Core 3.1.2.1 allows. */
val SUPPORTED_SCOPES = setOf("openid", "profile", "email", "groups")

/**
 * How long a passkey sign-in counts for an app with [Client.alwaysPasskey]. Only the way from the login page back to
 * `/authorize` has to fit in, the passkey dialog itself comes before.
 */
val FRESH_SIGN_IN: Duration = 60.seconds

/** A PKCE `S256` challenge: Base64url of 32 bytes, always 43 characters. */
private val s256ChallengePattern = "[A-Za-z0-9_-]{43}".toRegex()

/** Parameters that identify the client and the redirect target. Problems with these never cause a redirect. */
private val identifyingParameters = setOf("client_id", "redirect_uri")

/**
 * A validated authorization request.
 *
 * @property prompt Values of `prompt`, empty when absent.
 * @property maxAgeSeconds `max_age`, `null` when absent.
 */
data class AuthorizeRequest(
    val client: Client,
    val redirectUri: String,
    val scopes: Set<String>,
    val state: String?,
    val nonce: String?,
    val codeChallenge: String?,
    val prompt: Set<String>,
    val maxAgeSeconds: Long?
)

/** Result of checking an authorization request. */
sealed interface AuthorizeValidation {
    /** Client or redirect URI are not trustworthy: show the error, never redirect (open redirector otherwise). */
    data class ShowError(val message: String) : AuthorizeValidation

    /** Client and redirect URI are fine, the rest is not: send the error back to the app. */
    data class RedirectError(val location: String) : AuthorizeValidation

    /** Everything is fine. */
    data class Valid(val request: AuthorizeRequest) : AuthorizeValidation
}

/** What `/authorize` does once the request is valid. */
sealed interface AuthorizeDecision {
    /** No suitable session: the user has to sign in with a passkey first. */
    data object Login : AuthorizeDecision

    /** Redirect to the app with an error, e.g. `login_required`. */
    data class Redirect(val location: String) : AuthorizeDecision

    /** A code was issued for [user], redirect to the app. */
    data class Issued(val location: String, val user: User) : AuthorizeDecision

    /** The user is not in any of the client's `allowedGroups`: redirect with `access_denied`. */
    data class Denied(val location: String, val user: User) : AuthorizeDecision
}

/** Checks authorization requests and issues codes. Stateless apart from the codes. */
class AuthorizationService(
    private val issuer: String,
    private val clients: ClientRepository,
    private val codes: CodeRepository,
    private val hints: ClientHintRepository,
    private val clock: () -> Long = System::currentTimeMillis
) {

    /**
     * Validates the parameters of `/authorize`. Every parameter may appear at most once (RFC 6749 section 3.1).
     * PKCE with `S256` is required unless the client has `pkce: false`. `plain` is always rejected, and a challenge
     * sent by a client without the requirement is checked like any other.
     */
    fun validate(parameters: Map<String, List<String>>): AuthorizeValidation {
        val duplicated = parameters.filterValues { it.size > 1 }.keys
        if (duplicated.any { it in identifyingParameters }) return AuthorizeValidation.ShowError("Parameters must not repeat.")
        fun single(name: String): String? = parameters[name]?.firstOrNull()?.takeIf { it.isNotEmpty() }

        val client = clients.find(single("client_id")) ?: return AuthorizeValidation.ShowError("Unknown client.")
        val redirectUri = single("redirect_uri") ?: return AuthorizeValidation.ShowError("The redirect URI is missing.")
        if (redirectUri !in client.redirectUris) return AuthorizeValidation.ShowError("The redirect URI is not registered for ${client.name}.")

        val state = single("state")
        fun fail(error: OAuthError) = AuthorizeValidation.RedirectError(errorLocation(redirectUri, error, state))

        if (duplicated.isNotEmpty()) return fail(OAuthError.invalidRequest("Parameters must not repeat: ${duplicated.joinToString()}"))
        if (parameters.containsKey("request")) return fail(OAuthError.requestNotSupported("Request objects are not supported"))
        if (parameters.containsKey("request_uri")) return fail(OAuthError.requestUriNotSupported("Request URIs are not supported"))
        if (single("response_type") != "code") return fail(OAuthError.unsupportedResponseType("Only response_type=code is supported"))
        val responseMode = single("response_mode")
        if (responseMode != null && responseMode != "query") return fail(OAuthError.invalidRequest("Only response_mode=query is supported"))

        val requestedScopes = single("scope")?.split(" ")?.filter { it.isNotEmpty() }?.toSet().orEmpty()
        if ("openid" !in requestedScopes) return fail(OAuthError.invalidScope("The scope must contain openid"))

        val method = single("code_challenge_method")
        val rawChallenge = single("code_challenge")
        val challenge = when {
            rawChallenge == null && method == null && client.pkce.not() -> null
            rawChallenge == null || method != "S256" || rawChallenge.matches(s256ChallengePattern).not() ->
                return fail(OAuthError.invalidRequest("PKCE with code_challenge_method=S256 is required"))
            else -> rawChallenge
        }
        if (challenge != null && client.pkce.not()) hints.recordPkce(client.id)

        val prompt = single("prompt")?.split(" ")?.filter { it.isNotEmpty() }?.toSet().orEmpty()
        if ("none" in prompt && prompt.size > 1) return fail(OAuthError.invalidRequest("prompt=none cannot be combined"))

        val maxAgeText = single("max_age")
        val maxAge = maxAgeText?.toLongOrNull()
        if (maxAgeText != null && (maxAge == null || maxAge < 0)) return fail(OAuthError.invalidRequest("max_age must be a non-negative number"))

        return AuthorizeValidation.Valid(
            AuthorizeRequest(
                client = client,
                redirectUri = redirectUri,
                scopes = requestedScopes intersect SUPPORTED_SCOPES,
                state = state,
                nonce = single("nonce"),
                codeChallenge = challenge,
                prompt = prompt,
                maxAgeSeconds = maxAge
            )
        )
    }

    /**
     * Decides what to do with a valid [request] and the browser's [session]. A session counts only when nobody asks
     * for a new sign-in: neither the app (`prompt=login`, an exceeded `max_age`) nor its settings here
     * ([Client.alwaysPasskey]).
     */
    fun decide(request: AuthorizeRequest, session: ActiveSession?): AuthorizeDecision {
        val usableSession = session?.takeIf { needsNewSignIn(request, it).not() }

        if (usableSession == null) {
            val silent = "none" in request.prompt
            return if (silent) AuthorizeDecision.Redirect(errorLocation(request.redirectUri, OAuthError.loginRequired("A sign-in with a passkey is needed"), request.state))
            else AuthorizeDecision.Login
        }
        if (request.client.admits(usableSession.user.groups).not()) {
            val denied = OAuthError.accessDenied("Your account may not sign in to ${request.client.name}")
            return AuthorizeDecision.Denied(errorLocation(request.redirectUri, denied, request.state), usableSession.user)
        }

        val code = codes.issue(
            clientId = request.client.id,
            userId = usableSession.user.id,
            redirectUri = request.redirectUri,
            scopes = request.scopes,
            nonce = request.nonce,
            codeChallenge = request.codeChallenge,
            authTime = usableSession.authTime
        )
        clients.recordSignIn(request.client.id)
        val parameters = listOf("code" to code, "state" to request.state, "iss" to issuer)
        return AuthorizeDecision.Issued(appendQuery(request.redirectUri, parameters), usableSession.user)
    }

    /**
     * `prompt` and `max_age` travel in the browser's address, where whoever has the session can remove them. The
     * check for [Client.alwaysPasskey] therefore uses only what the server knows. `prompt=none` asks for a silent
     * sign-in, which such an app never gets.
     */
    private fun needsNewSignIn(request: AuthorizeRequest, session: ActiveSession): Boolean {
        val age = clock() - session.authTime
        val tooOldForRequest = request.maxAgeSeconds?.let { age > it * 1000 } ?: false
        val tooOldForClient = request.client.alwaysPasskey && ("none" in request.prompt || age > FRESH_SIGN_IN.inWholeMilliseconds)
        return "login" in request.prompt || tooOldForRequest || tooOldForClient
    }

    private fun errorLocation(redirectUri: String, error: OAuthError, state: String?) = appendQuery(
        redirectUri,
        listOf("error" to error.code, "error_description" to error.description, "state" to state, "iss" to issuer)
    )
}

/**
 * Appends [parameters] (pairs with a `null` value are skipped) to [uri], which may have a query already. [uri] stays
 * as it is when nothing is left to append.
 */
fun appendQuery(uri: String, parameters: List<Pair<String, String?>>): String {
    val query = parameters.filter { it.second != null }
        .joinToString("&") { (name, value) -> "${encode(name)}=${encode(value!!)}" }
    if (query.isEmpty()) return uri
    val separator = if (uri.contains('?')) "&" else "?"
    return uri + separator + query
}

/**
 * Removes the parameters that force a new login (`prompt`, `max_age`) from an authorization request. Used for
 * the way back after the login: the fresh session satisfies them, and keeping them would loop forever.
 */
fun withoutReauthentication(parameters: Map<String, List<String>>): Map<String, List<String>> =
    parameters.filterKeys { it != "prompt" && it != "max_age" }

/** Builds the relative URL of an authorization request from [parameters]. */
fun authorizePath(parameters: Map<String, List<String>>): String =
    "/authorize?" + parameters.flatMap { (name, values) -> values.map { "${encode(name)}=${encode(it)}" } }.joinToString("&")

private fun encode(value: String) = URLEncoder.encode(value, Charsets.UTF_8)
