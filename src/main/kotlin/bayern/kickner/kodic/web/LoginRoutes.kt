package bayern.kickner.kodic.web

import bayern.kickner.kodic.ResultOf2
import bayern.kickner.kodic.audit.AuditAction
import bayern.kickner.kodic.passkey.CeremonyStart
import bayern.kickner.kodic.user.User
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.net.URI
import java.net.URLDecoder

/** Login with a passkey: the page, the start of the ceremony and its verification. */
fun Route.loginRoutes(services: Services) {
    get("/login") {
        val returnPath = safeReturnPath(call.request.queryParameters["return"])
        // A login for an app always shows the page, even with a session: it may be a prompt=login re-authentication
        val alreadySignedIn = returnPath == "/account" && services.sessionOf(call) != null
        if (alreadySignedIn) return@get call.respondRedirect("/account")
        val appName = clientIdOf(returnPath)?.let { services.clients.find(it)?.name }
        call.respondAuthPage(appName?.let { "Sign in to $it" } ?: "Sign in") {
            loginView(appName, returnPath, noticeText(call.request.queryParameters["notice"]))
        }
    }

    post("/login/start") {
        if (call.isSameOrigin(services.config.origin).not()) return@post call.respondJsonError("Request rejected", HttpStatusCode.Forbidden)
        if (services.allow(call, "login-start").not()) return@post call.respondJsonError("Too many attempts, wait a minute", HttpStatusCode.TooManyRequests)
        call.respondCeremony(services.passkeyService.startLogin())
    }

    post("/login/finish") {
        if (call.isSameOrigin(services.config.origin).not()) return@post call.respondJsonError("Request rejected", HttpStatusCode.Forbidden)
        if (services.allow(call, "login").not()) return@post call.respondJsonError("Too many attempts, wait a minute", HttpStatusCode.TooManyRequests)
        val body = call.receiveJsonObject() ?: return@post call.respondJsonError("Invalid request")
        val ceremonyId = body.string("ceremonyId") ?: return@post call.respondJsonError("Invalid request")
        val credential = body.credentialJson() ?: return@post call.respondJsonError("Invalid request")

        when (val result = services.passkeyService.finishLogin(ceremonyId, credential)) {
            is ResultOf2.Success -> {
                call.startSession(services, result.value)
                services.audit.record(AuditAction.LOGIN, actor = result.value.username, ip = services.addressOf(call))
                call.respondJson(buildJsonObject { put("redirect", safeReturnPath(body.string("return"))) })
            }

            is ResultOf2.Failure -> {
                services.failedLogins.record(services.addressOf(call))
                call.respondJsonError(result.value.message)
            }
        }
    }
}

/** The `client_id` inside a safe `/authorize?...` return path, to name the app on the login page. */
internal fun clientIdOf(returnPath: String): String? {
    if (returnPath.startsWith("/authorize?").not()) return null
    val query = runCatching { URI(returnPath).rawQuery }.getOrNull() ?: return null
    return query.split("&").firstOrNull { it.startsWith("client_id=") }?.substringAfter("=")?.let { URLDecoder.decode(it, Charsets.UTF_8) }
}

/** Replaces any session of the browser with a fresh one for [user] (no session fixation). */
fun ApplicationCall.startSession(services: Services, user: User) {
    services.sessions.revoke(sessionCookie)
    val token = services.sessions.create(user.id)
    setSessionCookie(token, services.sessions.lifetimeSeconds)
}

/** Sends a ceremony start to `kodic.js`: `{"ceremonyId": ..., "publicKey": {...}}`. */
suspend fun ApplicationCall.respondCeremony(start: CeremonyStart) {
    val options = Json.parseToJsonElement(start.optionsJson).jsonObject
    respondJson(JsonObject(options + ("ceremonyId" to JsonPrimitive(start.ceremonyId))))
}
