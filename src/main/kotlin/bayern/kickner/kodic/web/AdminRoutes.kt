package bayern.kickner.kodic.web

import bayern.kickner.kodic.audit.AuditCategory
import bayern.kickner.kodic.audit.AuditFilter
import bayern.kickner.kodic.session.ActiveSession
import bayern.kickner.kodic.user.Profile
import bayern.kickner.kodic.user.normalizeEmail
import bayern.kickner.kodic.user.parseGroups
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingContext
import io.ktor.server.routing.get
import io.ktor.server.routing.post

/** Administration: users, invites and activity. Only for admins, apps are in [appRoutes]. */
fun Route.adminRoutes(services: Services) {
    get("/admin") {
        val session = call.adminPage(services) ?: return@get
        call.respondUsers(services, session, notice = noticeText(call.request.queryParameters["notice"]))
    }

    get("/admin/users/{id}") {
        val session = call.adminPage(services) ?: return@get
        val user = services.users.findById(call.parameters["id"].orEmpty())
            ?: return@get call.respondUsers(services, session, error = "User not found.", status = HttpStatusCode.NotFound)
        call.respondUserEdit(services, session, user.id, notice = noticeText(call.request.queryParameters["notice"]))
    }

    get("/admin/activity") {
        val session = call.adminPage(services) ?: return@get
        val query = call.request.queryParameters
        val now = services.clock()
        val period = Period.entries.firstOrNull { it.key == query["period"] } ?: Period.WEEK
        val category = AuditCategory.entries.firstOrNull { it.name.equals(query["event"], ignoreCase = true) }
        val user = query["user"]?.ifBlank { null }
        val app = query["app"]?.ifBlank { null }
        val filter = AuditFilter(user = user, category = category, app = app, since = period.millis?.let { now - it })
        val page = services.audit.query(filter, page = query["page"]?.toIntOrNull() ?: 0)
        val state = ActivityState(session.user, page, user, category, app, period, services.users.list().map { it.username }, services.clients.all().map { it.name }, call.localNow(services))
        call.respondAppPage("Activity", session.user, Section.ACTIVITY) { activityView(state) }
    }

    confirmedAdminPost(services, "/admin/invites") { form, confirmed ->
        AdminIntent.Invite(
            username = form["username"].orEmpty().trim().lowercase(),
            profile = Profile(form["displayName"].orEmpty(), normalizeEmail(form["email"]), form["emailVerified"] == "true", chosenGroups(form)),
            isAdmin = form["isAdmin"] == "true",
            confirmed = confirmed
        )
    }
    adminPost(services, "/admin/invites/{id}/revoke") { AdminIntent.RevokeInvite(call.parameters["id"].orEmpty()) }
    adminPost(services, "/admin/users/{id}") { form ->
        AdminIntent.UpdateUser(
            call.parameters["id"].orEmpty(),
            Profile(form["displayName"].orEmpty(), normalizeEmail(form["email"]), form["emailVerified"] == "true", chosenGroups(form))
        )
    }
    adminPost(services, "/admin/users/{id}/disable") { AdminIntent.Disable(call.parameters["id"].orEmpty()) }
    adminPost(services, "/admin/users/{id}/enable") { AdminIntent.Enable(call.parameters["id"].orEmpty()) }
    adminPost(services, "/admin/users/{id}/delete") { AdminIntent.Delete(call.parameters["id"].orEmpty()) }
    confirmedAdminPost(services, "/admin/users/{id}/passkey-link") { _, confirmed -> AdminIntent.PasskeyLink(call.parameters["id"].orEmpty(), confirmed) }

    // A role change hands out or takes away full control, so like an app change it needs a fresh passkey confirmation
    post("/admin/users/{id}/role") {
        val session = call.adminSession(services) ?: return@post
        val form = call.receiveParameters()
        val confirmed = services.confirmations.redeem(form["confirmation"], session.id)
        val intent = AdminIntent.SetAdmin(call.parameters["id"].orEmpty(), form["role"] == "admin", confirmed)
        call.respondAdminOutcome(services, session, services.adminController.handle(intent, session.user, services.addressOf(call)))
    }
}

/**
 * Like [adminPost], and redeems the passkey confirmation of this session. The intent decides whether it needs one:
 * whatever can give someone admin rights or a passkey for an admin account does.
 */
private fun Route.confirmedAdminPost(services: Services, path: String, intent: suspend RoutingContext.(io.ktor.http.Parameters, Boolean) -> AdminIntent) {
    post(path) {
        val session = call.adminSession(services) ?: return@post
        val form = call.receiveParameters()
        val confirmed = services.confirmations.redeem(form["confirmation"], session.id)
        call.respondAdminOutcome(services, session, services.adminController.handle(intent(form, confirmed), session.user, services.addressOf(call)))
    }
}

/** One admin action: checks session, origin and role, turns the form into an intent and answers its outcome. */
private fun Route.adminPost(services: Services, path: String, intent: suspend RoutingContext.(io.ktor.http.Parameters) -> AdminIntent) {
    post(path) {
        val session = call.adminSession(services) ?: return@post
        val outcome = services.adminController.handle(intent(call.receiveParameters()), session.user, services.addressOf(call))
        call.respondAdminOutcome(services, session, outcome)
    }
}

/** Answers the [outcome] of an admin action: redirect, the link page or the form again with the error. */
private suspend fun ApplicationCall.respondAdminOutcome(services: Services, session: ActiveSession, outcome: Outcome) {
    when (outcome) {
        is Outcome.Redirect -> respondRedirect(outcome.path)
        is Outcome.ShowLink -> {
            val state = LinkState(session.user, outcome.title, services.config.issuer + outcome.path, outcome.username, outcome.expiresAt, outcome.details, localNow(services))
            respondAppPage(outcome.title, session.user, Section.ADMIN) { linkView(state) }
        }

        is Outcome.Failed -> {
            val userId = outcome.userId
            if (userId != null && services.users.findById(userId) != null) respondUserEdit(services, session, userId, error = outcome.message, status = HttpStatusCode.BadRequest)
            else respondUsers(services, session, error = outcome.message, status = HttpStatusCode.BadRequest)
        }
    }
}

/** The groups ticked in a user form plus the one typed into "New group". */
private fun chosenGroups(form: io.ktor.http.Parameters): Set<String> =
    form.getAll("groups").orEmpty().map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet() + parseGroups(form["newGroup"])

/** The session of an admin opening a page. Answers with a redirect or an error page and returns `null` otherwise. */
internal suspend fun ApplicationCall.adminPage(services: Services): ActiveSession? {
    val session = services.sessionOf(this)
    if (session == null) {
        respondRedirect("/login")
        return null
    }
    if (session.user.isAdmin.not()) {
        respondMessage("Administration", "Only admins can open this page.", HttpStatusCode.Forbidden, "Back to your account", "/account")
        return null
    }
    return session
}

/** A form post by an admin. Answers with an error and returns `null` otherwise. */
internal suspend fun ApplicationCall.adminSession(services: Services): ActiveSession? {
    val session = formSession(services) ?: return null
    if (session.user.isAdmin) return session
    respondMessage("Administration", "Only admins can do this.", HttpStatusCode.Forbidden, "Back to your account", "/account")
    return null
}

private suspend fun ApplicationCall.respondUsers(
    services: Services,
    session: ActiveSession,
    notice: String? = null,
    error: String? = null,
    status: HttpStatusCode = HttpStatusCode.OK
) {
    val state = AdminUsersState(
        viewer = session.user,
        users = services.users.list(),
        passkeyCounts = services.passkeys.countByUser(),
        lastUse = services.passkeys.lastUseByUser(),
        invites = services.invites.openInvites(),
        knownGroups = services.knownGroups(),
        now = localNow(services)
    )
    respondAppPage("Users", session.user, Section.ADMIN, status, notice, error) { adminUsersView(state) }
}

private suspend fun ApplicationCall.respondUserEdit(
    services: Services,
    session: ActiveSession,
    userId: String,
    notice: String? = null,
    error: String? = null,
    status: HttpStatusCode = HttpStatusCode.OK
) {
    val user = services.users.findById(userId) ?: return respondUsers(services, session, error = "User not found.", status = HttpStatusCode.NotFound)
    val state = UserEditState(session.user, user, services.passkeys.listForUser(user.id), services.knownGroups(), localNow(services))
    respondAppPage(user.displayName, session.user, Section.ADMIN, status, notice, error) { userEditView(state) }
}
