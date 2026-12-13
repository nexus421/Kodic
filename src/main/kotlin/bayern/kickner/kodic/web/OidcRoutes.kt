package bayern.kickner.kodic.web

import bayern.kickner.kodic.audit.AuditAction
import bayern.kickner.kodic.oidc.AuthorizeDecision
import bayern.kickner.kodic.oidc.AuthorizeValidation
import bayern.kickner.kodic.oidc.OAuthError
import bayern.kickner.kodic.oidc.TokenRequest
import bayern.kickner.kodic.oidc.appendQuery
import bayern.kickner.kodic.oidc.audienceOfIdTokenHint
import bayern.kickner.kodic.oidc.authorizePath
import bayern.kickner.kodic.oidc.claimsFor
import bayern.kickner.kodic.oidc.discoveryDocument
import bayern.kickner.kodic.oidc.toJson
import bayern.kickner.kodic.oidc.withoutReauthentication
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.header
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.header
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import bayern.kickner.kodic.ResultOf2
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64

/** The OpenID Connect endpoints: discovery, keys, authorize, token, userinfo and logout. */
fun Route.oidcRoutes(services: Services) {
    val issuer = services.config.issuer

    get("/.well-known/openid-configuration") { call.respondJson(discoveryDocument(issuer)) }
    get("/jwks") { call.respondText(services.keys.publicJwkSetJson, ContentType.Application.Json) }

    // OIDC Core 3.1.2.1 requires GET and POST. A cross-site POST carries no Lax cookie, so it always asks for a login.
    get("/authorize") { call.handleAuthorize(services, call.request.queryParameters.toMultiMap()) }
    post("/authorize") { call.handleAuthorize(services, call.receiveParameters().toMultiMap()) }

    post("/token") { call.handleToken(services) }

    get("/userinfo") { call.handleUserInfo(services) }
    post("/userinfo") { call.handleUserInfo(services) }

    get("/logout") {
        val keep = listOf("client_id", "post_logout_redirect_uri", "state", "id_token_hint")
        val parameters = keep.mapNotNull { name -> call.request.queryParameters[name]?.let { name to it } }.toMap()
        // The form posts here and is then redirected to the app. CSP form-action also covers that redirect, so this
        // one page allows the registered target's origin, nothing else
        logoutTarget(services, parameters)?.let { target -> call.allowFormTarget(target) }
        call.respondAuthPage("Sign out", footerText = null) { logoutView(parameters) }
    }

    post("/logout") {
        if (call.isSameOrigin(services.config.origin).not()) return@post call.respondMessage("Sign out", "Request rejected.", HttpStatusCode.Forbidden)
        val form = call.receiveParameters()
        services.sessionOf(call)?.let { services.audit.record(AuditAction.LOGOUT, actor = it.user.username, ip = services.addressOf(call)) }
        services.sessions.revoke(call.sessionCookie)
        call.clearSessionCookie()

        val target = logoutTarget(services, form.names().associateWith { form[it].orEmpty() })
        if (target != null) call.respondRedirect(appendQuery(target, listOf("state" to form["state"])))
        else call.respondRedirect("/login?notice=logged-out")
    }
}

private suspend fun ApplicationCall.handleAuthorize(services: Services, parameters: Map<String, List<String>>) {
    when (val validation = services.authorization.validate(parameters)) {
        is AuthorizeValidation.ShowError -> respondMessage("Sign-in failed", validation.message, HttpStatusCode.BadRequest)
        is AuthorizeValidation.RedirectError -> respondRedirect(validation.location)
        is AuthorizeValidation.Valid -> when (val decision = services.authorization.decide(validation.request, services.sessionOf(this))) {
            is AuthorizeDecision.Redirect -> respondRedirect(decision.location)
            is AuthorizeDecision.Issued -> {
                services.audit.record(AuditAction.APP_SIGN_IN, actor = decision.user.username, app = validation.request.client.name, ip = services.addressOf(this))
                respondRedirect(decision.location)
            }

            is AuthorizeDecision.Denied -> {
                services.audit.record(AuditAction.ACCESS_DENIED_GROUP, actor = decision.user.username, app = validation.request.client.name, ip = services.addressOf(this))
                respondRedirect(decision.location)
            }

            is AuthorizeDecision.Login -> {
                val back = authorizePath(withoutReauthentication(parameters))
                respondRedirect("/login?return=" + URLEncoder.encode(back, Charsets.UTF_8))
            }
        }
    }
}

private suspend fun ApplicationCall.handleToken(services: Services) {
    response.header(HttpHeaders.Pragma, "no-cache")
    if (services.allow(this, "token").not()) return respondOAuthError(OAuthError("invalid_request", "Too many requests", 429))

    val form = receiveParameters().toMultiMap()
    val repeated = form.filterValues { it.size > 1 }.keys
    if (repeated.isNotEmpty()) return respondOAuthError(OAuthError.invalidRequest("Parameters must not repeat"))
    fun single(name: String) = form[name]?.firstOrNull()?.ifEmpty { null }

    val authorization = request.header(HttpHeaders.Authorization)
    // RFC 6749 section 5.2: a client that tried Basic gets 401 with a Basic challenge, also when the header is broken
    val basic = authorization?.let { parseBasicAuthorization(it) ?: return respondOAuthError(OAuthError.invalidClient("Malformed Authorization header"), basicUsed = true) }
    if (basic != null && single("client_secret") != null) return respondOAuthError(OAuthError.invalidRequest("Use only one client authentication method"))
    if (basic != null && single("client_id") != null && single("client_id") != basic.first) {
        return respondOAuthError(OAuthError.invalidRequest("client_id does not match the Authorization header"))
    }

    val tokenRequest = TokenRequest(
        grantType = single("grant_type"),
        code = single("code"),
        redirectUri = single("redirect_uri"),
        codeVerifier = single("code_verifier"),
        clientId = basic?.first ?: single("client_id"),
        clientSecret = basic?.second ?: single("client_secret")
    )
    when (val result = services.tokens.exchange(tokenRequest)) {
        is ResultOf2.Success -> respondJson(result.value.body)
        is ResultOf2.Failure -> respondOAuthError(result.value, basicUsed = basic != null)
    }
}

private suspend fun ApplicationCall.handleUserInfo(services: Services) {
    val token = request.header(HttpHeaders.Authorization)?.takeIf { it.startsWith("Bearer ", ignoreCase = true) }?.substring(7)?.trim()
    val resolved = token?.let { services.accessTokens.resolve(it) }
    if (resolved == null) {
        response.header(HttpHeaders.WWWAuthenticate, "Bearer error=\"invalid_token\"")
        return respondJson(buildJsonObject { put("error", "invalid_token") }, HttpStatusCode.Unauthorized)
    }
    respondJson(claimsFor(resolved.user, resolved.scopes).toJson())
}

private suspend fun ApplicationCall.respondOAuthError(error: OAuthError, basicUsed: Boolean = false) {
    if (error.status == 401 && basicUsed) response.header(HttpHeaders.WWWAuthenticate, "Basic realm=\"kodic\"")
    respondJson(
        buildJsonObject {
            put("error", error.code)
            put("error_description", error.description)
        },
        HttpStatusCode.fromValue(error.status)
    )
}

/**
 * Parses `Authorization: Basic ...` into client ID and secret. Both are form-encoded before Base64 (RFC 6749
 * section 2.3.1), so they are decoded twice. `null` when the header is not valid Basic authentication.
 */
internal fun parseBasicAuthorization(header: String): Pair<String, String>? {
    if (header.startsWith("Basic ", ignoreCase = true).not()) return null
    val decoded = runCatching { String(Base64.getDecoder().decode(header.substring(6).trim()), Charsets.UTF_8) }.getOrNull() ?: return null
    val separator = decoded.indexOf(':')
    if (separator < 0) return null
    return runCatching {
        URLDecoder.decode(decoded.substring(0, separator), Charsets.UTF_8) to URLDecoder.decode(decoded.substring(separator + 1), Charsets.UTF_8)
    }.getOrNull()
}

/**
 * The `post_logout_redirect_uri` from [parameters] when it is registered for the client named by `client_id` or
 * `id_token_hint`, otherwise `null`.
 */
private fun logoutTarget(services: Services, parameters: Map<String, String>): String? {
    val clientId = parameters["client_id"]?.ifEmpty { null }
        ?: parameters["id_token_hint"]?.let { audienceOfIdTokenHint(it, services.keys, services.config.issuer) }
    val client = services.clients.find(clientId) ?: return null
    return parameters["post_logout_redirect_uri"]?.takeIf { it in client.postLogoutRedirectUris }
}
