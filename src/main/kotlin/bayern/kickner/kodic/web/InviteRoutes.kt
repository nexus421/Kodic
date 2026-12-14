package bayern.kickner.kodic.web

import bayern.kickner.kodic.ResultOf2
import bayern.kickner.kodic.audit.AuditAction
import bayern.kickner.kodic.notify.KodicEvent
import bayern.kickner.kodic.passkey.cleanPasskeyLabel
import bayern.kickner.kodic.security.sha256Hex
import bayern.kickner.kodic.user.InviteKind
import bayern.kickner.kodic.user.SetupProfile
import bayern.kickner.kodic.user.normalizeEmail
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Invite links: show the page, create the passkey, redeem the invite. */
fun Route.inviteRoutes(services: Services) {
    get("/invite/{token}") {
        val token = call.parameters["token"].orEmpty()
        val invite = services.invites.peek(token)
            ?: return@get call.respondMessage("Invite", "This invite link is invalid, expired or already used.", HttpStatusCode.NotFound, "Go to sign in", "/login")
        val view = when (val kind = invite.kind) {
            is InviteKind.NewUser if kind.isSetup -> InviteView.Setup
            is InviteKind.NewUser -> InviteView.NewUser(kind.username, kind.profile.displayName)
            is InviteKind.AddPasskey -> InviteView.AddPasskey(kind.user.username)
        }
        val title = when (view) {
            InviteView.Setup -> "Set up Kodic"
            is InviteView.NewUser -> "Create your account"
            is InviteView.AddPasskey -> "Add a passkey"
        }
        call.respondAuthPage(title) { inviteView(token, view) }
    }

    post("/invite/{token}/start") {
        if (call.isSameOrigin(services.config.origin).not()) return@post call.respondJsonError("Request rejected", HttpStatusCode.Forbidden)
        if (services.allow(call, "invite").not()) return@post call.respondJsonError("Too many attempts, wait a minute", HttpStatusCode.TooManyRequests)
        val token = call.parameters["token"].orEmpty()
        val invite = services.invites.peek(token) ?: return@post call.respondJsonError("This invite link is invalid, expired or already used.")
        val body = call.receiveJsonObject() ?: return@post call.respondJsonError("Invalid request")

        // Only the first-admin setup lets the user choose a profile, other invites ignore these fields
        val profile = body.string("username")?.let { username ->
            SetupProfile(username.trim().lowercase(), body.string("displayName").orEmpty(), normalizeEmail(body.string("email")))
        }
        when (val identity = services.invites.identityFor(invite, profile)) {
            is ResultOf2.Success -> call.respondCeremony(services.passkeyService.startRegistration(identity.value, inviteBinding(token)))
            is ResultOf2.Failure -> call.respondJsonError(identity.value.message)
        }
    }

    post("/invite/{token}/finish") {
        if (call.isSameOrigin(services.config.origin).not()) return@post call.respondJsonError("Request rejected", HttpStatusCode.Forbidden)
        if (services.allow(call, "invite").not()) return@post call.respondJsonError("Too many attempts, wait a minute", HttpStatusCode.TooManyRequests)
        val token = call.parameters["token"].orEmpty()
        val body = call.receiveJsonObject() ?: return@post call.respondJsonError("Invalid request")
        val ceremonyId = body.string("ceremonyId") ?: return@post call.respondJsonError("Invalid request")
        val credential = body.credentialJson() ?: return@post call.respondJsonError("Invalid request")
        val label = body.string("label").orEmpty()

        val (identity, registration) = when (val verified = services.passkeyService.finishRegistration(ceremonyId, inviteBinding(token), credential)) {
            is ResultOf2.Success -> verified.value
            is ResultOf2.Failure -> return@post call.respondJsonError(verified.value.message)
        }
        val invite = services.invites.peek(token)
        when (val redeemed = services.invites.redeem(token, identity, registration, label)) {
            is ResultOf2.Success -> {
                val user = redeemed.value
                val ip = services.addressOf(call)
                val passkeyLabel = cleanPasskeyLabel(label)
                if (invite?.kind is InviteKind.AddPasskey) {
                    services.audit.record(AuditAction.PASSKEY_ADDED, actor = user.username, ip = ip, detail = "$passkeyLabel, from a passkey link")
                    services.notifier.send(KodicEvent.PasskeyAdded(user.username, passkeyLabel))
                } else {
                    val setup = (invite?.kind as? InviteKind.NewUser)?.isSetup == true
                    services.audit.record(AuditAction.USER_CREATED, actor = user.username, target = user.username, ip = ip, detail = if (setup) "first admin" else "from an invite")
                    services.notifier.send(KodicEvent.UserCreated(user.username))
                }
                call.startSession(services, user)
                call.respondJson(buildJsonObject { put("redirect", "/account") })
            }

            is ResultOf2.Failure -> call.respondJsonError(redeemed.value.message)
        }
    }
}

/** Binds a passkey ceremony to the invite it was started for. The hash keeps the token out of memory dumps. */
private fun inviteBinding(token: String) = "invite:${sha256Hex(token)}"
