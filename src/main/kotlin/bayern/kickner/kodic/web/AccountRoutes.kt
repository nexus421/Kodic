package bayern.kickner.kodic.web

import bayern.kickner.kodic.ResultOf2
import bayern.kickner.kodic.audit.AuditFilter
import bayern.kickner.kodic.audit.AuditAction
import bayern.kickner.kodic.notify.KodicEvent
import bayern.kickner.kodic.passkey.PendingIdentity
import bayern.kickner.kodic.session.ActiveSession
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

/** Recent events on the account page. */
private const val ACCOUNT_ACTIVITY = 6

/** The signed-in user's own page: passkeys add, rename, remove. */
fun Route.accountRoutes(services: Services) {
    get("/account") {
        val session = services.sessionOf(call) ?: return@get call.respondRedirect("/login")
        val user = session.user
        val state = AccountState(
            user = user,
            passkeys = services.passkeys.listForUser(user.id),
            // Only this account's history, not that of a deleted one with the same name, and no admin's address
            activity = services.audit.query(AuditFilter(user = user.username, since = user.createdAt), pageSize = ACCOUNT_ACTIVITY).entries
                .map { if (it.actor == user.username) it else it.copy(ip = null) },
            now = call.localNow(services)
        )
        call.respondAppPage("Account", user, Section.ACCOUNT, notice = noticeText(call.request.queryParameters["notice"])) { accountView(state) }
    }

    post("/account/passkeys/start") {
        val session = call.scriptSession(services) ?: return@post
        val user = session.user
        // A new passkey of an admin passes every later step-up, so a session alone must not be enough to add one
        if (user.isAdmin && services.confirmations.redeem(call.receiveJsonObject()?.string("confirmation"), session.id).not()) {
            return@post call.respondJsonError("Confirm with one of your passkeys first.", HttpStatusCode.Forbidden)
        }
        val identity = PendingIdentity(UUID.fromString(user.id), user.username, user.displayName, user.email)
        call.respondCeremony(services.passkeyService.startRegistration(identity, userBinding(user.id)))
    }

    post("/account/passkeys/finish") {
        val session = call.scriptSession(services) ?: return@post
        val body = call.receiveJsonObject() ?: return@post call.respondJsonError("Invalid request")
        val ceremonyId = body.string("ceremonyId") ?: return@post call.respondJsonError("Invalid request")
        val credential = body.credentialJson() ?: return@post call.respondJsonError("Invalid request")

        when (val verified = services.passkeyService.finishRegistration(ceremonyId, userBinding(session.user.id), credential)) {
            is ResultOf2.Success -> {
                val passkey = services.passkeys.add(session.user.id, verified.value.second, body.string("label").orEmpty())
                services.audit.record(AuditAction.PASSKEY_ADDED, actor = session.user.username, ip = services.addressOf(call), detail = passkey.label)
                services.notifier.send(KodicEvent.PasskeyAdded(session.user.username, passkey.label))
                call.respondJson(buildJsonObject { put("redirect", "/account?notice=passkey-added") })
            }

            is ResultOf2.Failure -> call.respondJsonError(verified.value.message)
        }
    }

    post("/account/passkeys/{id}/rename") {
        val session = call.formSession(services) ?: return@post
        val intent = AccountIntent.Rename(call.parameters["id"].orEmpty(), call.receiveParameters()["label"].orEmpty())
        call.respondOutcome(services.accountController.handle(intent, session.user, services.addressOf(call)))
    }

    post("/account/passkeys/{id}/delete") {
        val session = call.formSession(services) ?: return@post
        val intent = AccountIntent.Remove(call.parameters["id"].orEmpty(), session.id)
        call.respondOutcome(services.accountController.handle(intent, session.user, services.addressOf(call)))
    }
}

/** Redirects for the account page's outcomes, which never show a link or a failure page. */
private suspend fun ApplicationCall.respondOutcome(outcome: Outcome) = when (outcome) {
    is Outcome.Redirect -> respondRedirect(outcome.path)
    is Outcome.Failed, is Outcome.ShowLink -> respondRedirect("/account")
}

/** The session for a `fetch` call from `kodic.js`. Answers with a JSON error and returns `null` otherwise. */
private suspend fun ApplicationCall.scriptSession(services: Services): ActiveSession? {
    if (isSameOrigin(services.config.origin).not()) {
        respondJsonError("Request rejected", HttpStatusCode.Forbidden)
        return null
    }
    val session = services.sessionOf(this)
    if (session == null) respondJsonError("Please sign in again", HttpStatusCode.Unauthorized)
    return session
}

/** The session for a form post. Answers with an error page or a redirect to the login and returns `null` otherwise. */
internal suspend fun ApplicationCall.formSession(services: Services): ActiveSession? {
    if (isSameOrigin(services.config.origin).not()) {
        respondMessage("Request rejected", "The request did not come from this site.", HttpStatusCode.Forbidden)
        return null
    }
    val session = services.sessionOf(this)
    if (session == null) respondRedirect("/login")
    return session
}

/** Binds a passkey ceremony to the signed-in user who started it. */
private fun userBinding(userId: String) = "user:$userId"
