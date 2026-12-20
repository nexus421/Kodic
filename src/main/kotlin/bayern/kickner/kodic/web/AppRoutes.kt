package bayern.kickner.kodic.web

import bayern.kickner.kodic.ResultOf2
import bayern.kickner.kodic.session.ActiveSession
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * App management in the admin area: list, add, edit, new secret, delete. Every change needs a fresh passkey
 * confirmation (`/admin/confirm/...`), which `kodic.js` gets right before it submits the form.
 */
fun Route.appRoutes(services: Services) {
    get("/admin/apps") {
        val session = call.adminPage(services) ?: return@get
        val state = AppListState(session.user, services.clients.all(), call.localNow(services))
        call.respondAppPage("Apps", session.user, Section.ADMIN, notice = noticeText(call.request.queryParameters["notice"])) { appListView(state) }
    }

    get("/admin/apps/new") {
        val session = call.adminPage(services) ?: return@get
        call.respondAppForm(services, session, null, AppForm())
    }

    get("/admin/apps/{id}") {
        val session = call.adminPage(services) ?: return@get
        val client = services.clients.find(call.parameters["id"])
            ?: return@get call.respondRedirect("/admin/apps?notice=app-not-found")
        call.respondAppForm(services, session, client.id, AppForm.of(client), notice = noticeText(call.request.queryParameters["notice"]))
    }

    post("/admin/confirm/start") {
        val session = call.confirmingAdmin(services) ?: return@post
        call.respondCeremony(services.passkeyService.startConfirmation(session.user))
    }

    post("/admin/confirm/finish") {
        val session = call.confirmingAdmin(services) ?: return@post
        val body = call.receiveJsonObject() ?: return@post call.respondJsonError("Invalid request")
        val ceremonyId = body.string("ceremonyId") ?: return@post call.respondJsonError("Invalid request")
        val credential = body.credentialJson() ?: return@post call.respondJsonError("Invalid request")
        when (val result = services.passkeyService.finishConfirmation(ceremonyId, credential, session.user)) {
            is ResultOf2.Success -> call.respondJson(buildJsonObject { put("confirmation", services.confirmations.issue(session.id)) })
            is ResultOf2.Failure -> call.respondJsonError(result.value.message)
        }
    }

    appPost(services, "/admin/apps") { form, confirmed -> AppIntent.Create(form.toAppForm(confidential = form["runs"] != "browser"), confirmed) }
    appPost(services, "/admin/apps/{id}") { form, confirmed ->
        val clientId = call.parameters["id"].orEmpty()
        val confidential = services.clients.find(clientId)?.isPublic?.not() ?: true
        AppIntent.Update(clientId, form.toAppForm(confidential), confirmed)
    }
    appPost(services, "/admin/apps/{id}/secret") { _, confirmed -> AppIntent.RenewSecret(call.parameters["id"].orEmpty(), confirmed) }
    appPost(services, "/admin/apps/{id}/delete") { _, confirmed -> AppIntent.Delete(call.parameters["id"].orEmpty(), confirmed) }
}

/** The app form fields of a post. PKCE can only be switched off on the edit page of an app with secret. */
private fun Parameters.toAppForm(confidential: Boolean) = AppForm(
    name = this["name"].orEmpty(),
    confidential = confidential,
    redirectUris = this["redirectUris"].orEmpty(),
    postLogoutRedirectUris = this["postLogoutRedirectUris"].orEmpty(),
    restricted = this["access"] == "groups",
    groups = getAll("groups").orEmpty().toSet(),
    pkce = this["pkceOptional"] != "true"
)

/**
 * One app action: checks session, origin and role, redeems the passkey confirmation of this session, turns the form
 * into an intent and answers its outcome.
 */
private fun Route.appPost(services: Services, path: String, intent: suspend RoutingContext.(Parameters, Boolean) -> AppIntent) {
    post(path) {
        val session = call.adminSession(services) ?: return@post
        val form = call.receiveParameters()
        val confirmed = services.confirmations.redeem(form["confirmation"], session.id)
        when (val outcome = services.appController.handle(intent(form, confirmed), session.user, services.addressOf(call))) {
            is AppOutcome.Redirect -> call.respondRedirect(outcome.path)
            is AppOutcome.ShowSecret -> {
                val state = AppSecretState(session.user, outcome.client, outcome.secret, outcome.renewed, services.config.issuer)
                val title = if (outcome.renewed) "New secret for ${outcome.client.name}" else "${outcome.client.name} is ready"
                call.respondAppPage(title, session.user, Section.ADMIN) { appSecretView(state) }
            }

            is AppOutcome.Failed -> {
                val existing = outcome.clientId?.let { services.clients.find(it) }
                when {
                    outcome.clientId == null -> call.respondAppForm(services, session, null, outcome.form ?: AppForm(), error = outcome.message, status = HttpStatusCode.BadRequest)
                    existing != null -> call.respondAppForm(services, session, existing.id, outcome.form ?: AppForm.of(existing), error = outcome.message, status = HttpStatusCode.BadRequest)
                    else -> call.respondRedirect("/admin/apps?notice=app-not-found")
                }
            }
        }
    }
}

/** The admin behind a confirmation request (JSON). Answers with a JSON error and returns `null` otherwise. */
private suspend fun ApplicationCall.confirmingAdmin(services: Services): ActiveSession? {
    if (isSameOrigin(services.config.origin).not()) {
        respondJsonError("Request rejected", HttpStatusCode.Forbidden)
        return null
    }
    if (services.allow(this, "confirm").not()) {
        respondJsonError("Too many attempts, wait a minute", HttpStatusCode.TooManyRequests)
        return null
    }
    val session = services.sessionOf(this)
    if (session == null || session.user.isAdmin.not()) {
        respondJsonError("Only admins can do this.", HttpStatusCode.Forbidden)
        return null
    }
    return session
}

private suspend fun ApplicationCall.respondAppForm(
    services: Services,
    session: ActiveSession,
    clientId: String?,
    form: AppForm,
    notice: String? = null,
    error: String? = null,
    status: HttpStatusCode = HttpStatusCode.OK
) {
    val client = clientId?.let { services.clients.find(it) }
    val state = AppFormState(
        viewer = session.user,
        client = client,
        form = form,
        knownGroups = (services.knownGroups() + form.groups).toSortedSet().toList(),
        sendsPkce = client != null && client.id in services.clientHints.clientsSendingPkce(),
        issuer = services.config.issuer,
        now = localNow(services)
    )
    respondAppPage(client?.name ?: "Add an app", session.user, Section.ADMIN, status, notice, error) { appFormView(state) }
}
