package bayern.kickner.kodic.web

import bayern.kickner.kodic.audit.AuditCategory
import bayern.kickner.kodic.audit.AuditEntry
import bayern.kickner.kodic.audit.AuditPage
import bayern.kickner.kodic.config.ClientConfig
import bayern.kickner.kodic.passkey.MAX_LABEL_LENGTH
import bayern.kickner.kodic.passkey.Passkey
import bayern.kickner.kodic.user.OpenInvite
import bayern.kickner.kodic.user.User
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.id
import kotlinx.html.FormMethod
import kotlinx.html.InputType
import kotlinx.html.a
import kotlinx.html.button
import kotlinx.html.code
import kotlinx.html.details
import kotlinx.html.div
import kotlinx.html.form
import kotlinx.html.h2
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.li
import kotlinx.html.option
import kotlinx.html.p
import kotlinx.html.select
import kotlinx.html.span
import kotlinx.html.summary
import kotlinx.html.table
import kotlinx.html.tbody
import kotlinx.html.td
import kotlinx.html.th
import kotlinx.html.thead
import kotlinx.html.tr
import kotlinx.html.ul
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val dayFormat = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
private val timeFormat = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)

/** "Today", "Yesterday" or a date, in the host's zone. */
fun dayLabel(millis: Long, now: Long): String {
    val zone = ZoneId.systemDefault()
    val day = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
    val today = LocalDate.ofInstant(Instant.ofEpochMilli(now), zone)
    return when (day) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> dayFormat.format(day)
    }
}

/** "Today 09:12", "Yesterday 21:40" or "3 Dec 2026 18:02". */
fun shortTime(millis: Long, now: Long): String =
    "${dayLabel(millis, now)} ${timeFormat.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()))}"

// ---------------------------------------------------------------- account

/** Everything the account page shows. */
data class AccountState(val user: User, val passkeys: List<Passkey>, val activity: List<AuditEntry>, val now: Long)

/** The signed-in user's page: profile, passkeys, own activity. */
fun FlowContent.accountView(state: AccountState) {
    val user = state.user
    pageTitle("Account", "Your profile, passkeys and sign-ins.")
    div("grid split") {
        div("column") {
            card(classes = "card profile") {
                avatar(user, 68)
                div("profile-text") {
                    h2 { +user.displayName }
                    p("muted") {
                        +"@${user.username}"
                        if (user.email != null) {
                            +" · ${user.email} "
                            if (user.emailVerified) badge("verified", BadgeKind.OK) else badge("unverified", BadgeKind.MUTED)
                        }
                    }
                    if (user.groups.isNotEmpty()) div("chips") { user.groups.sorted().forEach { chip(it) } }
                }
                p("aside") { +"Name, mail and groups are set by your admin." }
            }
            card(classes = "card") {
                div("card-head") {
                    div {
                        h2 { +"Passkeys" }
                        p("muted") { +"Keep at least two, on different devices." }
                    }
                }
                if (state.passkeys.size < 2) banner("Only one passkey. Add a second one on another device, so a lost phone does not lock you out.", BadgeKind.WARN)
                ul("rows") {
                    state.passkeys.forEach { passkey -> li { passkeyRow(passkey, state.now, editable = true) } }
                }
                div("add-passkey") {
                    field("label", "Name of the new passkey", maxLength = MAX_LABEL_LENGTH, placeholder = "e.g. Laptop")
                    button(type = ButtonType.button, classes = "button primary") {
                        attributes["data-webauthn"] = "register"
                        attributes["data-start"] = "/account/passkeys/start"
                        attributes["data-finish"] = "/account/passkeys/finish"
                        icon(Icon.ADD)
                        +"Add passkey"
                    }
                }
                p("message") { id = "message"; attributes["role"] = "status"; attributes["aria-live"] = "polite" }
            }
        }
        card("Recent activity") {
            if (state.activity.isEmpty()) p("muted") { +"Nothing yet." }
            ul("rows") { state.activity.forEach { entry -> li { eventRow(entry, state.now, showUser = false) } } }
        }
    }
}

/** Icon for a passkey: a security key for USB/NFC/BLE, a phone for hybrid, otherwise the passkey symbol. */
private fun passkeyIcon(passkey: Passkey): Icon = when {
    passkey.transports.any { it in setOf("usb", "nfc", "ble") } -> Icon.KEY
    "hybrid" in passkey.transports -> Icon.SMARTPHONE
    else -> Icon.PASSKEY
}

private fun FlowContent.passkeyRow(passkey: Passkey, now: Long, editable: Boolean) {
    div("row") {
        span("tile") { icon(passkeyIcon(passkey)) }
        div("row-text") {
            p("row-title") { +passkey.label }
            p("muted small") {
                if (passkey.backedUp) +"Synced · "
                +"added ${dayLabel(passkey.createdAt, now)} · "
                +(passkey.lastUsedAt?.let { "used ${shortTime(it, now)}" } ?: "never used")
            }
        }
        if (editable) {
            details("rename") {
                summary("icon-button") { attributes["aria-label"] = "Rename ${passkey.label}"; attributes["title"] = "Rename"; icon(Icon.EDIT) }
                form(action = "/account/passkeys/${passkey.id}/rename", method = FormMethod.post, classes = "inline-form") {
                    input(type = InputType.text, name = "label") {
                        value = passkey.label
                        attributes["maxlength"] = MAX_LABEL_LENGTH.toString()
                        attributes["aria-label"] = "New name"
                    }
                    button(type = ButtonType.submit, classes = "button small") { +"Save" }
                }
            }
            iconAction("/account/passkeys/${passkey.id}/delete", Icon.DELETE, "Remove ${passkey.label}", danger = true)
        }
    }
}

/** Colour class of an audit category. */
private fun AuditCategory.css() = when (this) {
    AuditCategory.SIGN_IN -> "sign-in"
    AuditCategory.PASSKEY -> "passkey"
    AuditCategory.ADMIN -> "admin"
    AuditCategory.KEY -> "key"
    AuditCategory.PROBLEM -> "problem"
}

private fun AuditCategory.icon() = when (this) {
    AuditCategory.SIGN_IN -> Icon.LOGIN
    AuditCategory.PASSKEY -> Icon.PASSKEY
    AuditCategory.ADMIN -> Icon.ADMIN_PANEL_SETTINGS
    AuditCategory.KEY -> Icon.KEY
    AuditCategory.PROBLEM -> Icon.WARNING_FILLED
}

private fun FlowContent.eventRow(entry: AuditEntry, now: Long, showUser: Boolean) {
    div("row event ${entry.action.category.css()}") {
        span("dot") { icon(entry.action.category.icon(), 16) }
        div("row-text") {
            p("row-title") {
                if (showUser && entry.actor != null) +"${entry.actor}: "
                +entry.action.text
                if (entry.target != null && entry.target != entry.actor) +" · ${entry.target}"
            }
            p("muted small") {
                +shortTime(entry.millis, now)
                if (entry.ip != null) +" · ${entry.ip}"
                if (entry.detail != null) +" · ${entry.detail}"
            }
        }
        if (entry.app != null) chip(entry.app)
    }
}

// ---------------------------------------------------------------- admin

/** Everything the user list shows. */
data class AdminUsersState(
    val viewer: User,
    val users: List<User>,
    val passkeyCounts: Map<String, Int>,
    val lastUse: Map<String, Long>,
    val invites: List<OpenInvite>,
    val now: Long
)

/** Tabs of the admin area. */
private fun FlowContent.adminTabs(active: String) {
    div("tabs") {
        attributes["role"] = "tablist"
        listOf(Triple("users", "/admin", "Users" to Icon.GROUP), Triple("apps", "/admin/apps", "Apps" to Icon.APPS)).forEach { (key, href, label) ->
            a(href = href, classes = "tab") {
                attributes["role"] = "tab"
                attributes["aria-selected"] = (key == active).toString()
                icon(label.second, 18)
                +label.first
            }
        }
    }
}

/** The user list with open invites and the invite form. */
fun FlowContent.adminUsersView(state: AdminUsersState) {
    pageTitle("Users", "${state.users.size} account(s), ${state.invites.size} invite(s) open.")
    adminTabs("users")
    div("grid side") {
        card(classes = "card table-card") {
            table("table") {
                thead {
                    tr {
                        listOf("User", "Email", "Groups", "Passkeys", "Last used", "Status", "").forEach { th { attributes["scope"] = "col"; +it } }
                    }
                }
                tbody {
                    state.users.forEach { user ->
                        tr {
                            td {
                                attributes["data-label"] = "User"
                                div("who-cell") {
                                    avatar(user, 34)
                                    div {
                                        p("row-title") { +user.displayName }
                                        p("muted small") { +"@${user.username}"; if (user.isAdmin) { +" "; badge("admin", BadgeKind.BRAND) } }
                                    }
                                }
                            }
                            td {
                                attributes["data-label"] = "Email"
                                if (user.email == null) span("muted") { +"none" } else {
                                    span { +user.email }
                                    +" "
                                    if (user.emailVerified) badge("verified", BadgeKind.OK) else badge("unverified", BadgeKind.MUTED)
                                }
                            }
                            td {
                                attributes["data-label"] = "Groups"
                                if (user.groups.isEmpty()) span("muted") { +"none" } else div("chips") { user.groups.sorted().forEach { chip(it) } }
                            }
                            td { attributes["data-label"] = "Passkeys"; +(state.passkeyCounts[user.id] ?: 0).toString() }
                            td { attributes["data-label"] = "Last used"; +(state.lastUse[user.id]?.let { shortTime(it, state.now) } ?: "never") }
                            td {
                                attributes["data-label"] = "Status"
                                if (user.disabled) badge("Disabled", BadgeKind.MUTED) else badge("Active", BadgeKind.OK)
                            }
                            td("cell-actions") {
                                a(href = "/admin/users/${user.id}", classes = "icon-button") {
                                    attributes["aria-label"] = "Edit ${user.displayName}"
                                    attributes["title"] = "Edit"
                                    icon(Icon.EDIT)
                                }
                            }
                        }
                    }
                    state.invites.forEach { invite ->
                        tr("invite-row") {
                            td {
                                attributes["data-label"] = "User"
                                div("who-cell") {
                                    span("avatar pending") { icon(Icon.SCHEDULE, 18) }
                                    div {
                                        p("row-title") { +invite.profile.displayName }
                                        p("muted small") { +"@${invite.username}" }
                                    }
                                }
                            }
                            td { attributes["data-label"] = "Email"; +(invite.profile.email ?: "none") }
                            td {
                                attributes["data-label"] = "Groups"
                                if (invite.profile.groups.isEmpty()) span("muted") { +"none" } else div("chips") { invite.profile.groups.sorted().forEach { chip(it) } }
                            }
                            td { attributes["data-label"] = "Passkeys"; +"0" }
                            td { attributes["data-label"] = "Last used"; +"never" }
                            td {
                                attributes["data-label"] = "Status"
                                val hours = ((invite.expiresAt - state.now) / 3_600_000).coerceAtLeast(0)
                                badge("Invited · ${hours} h left", BadgeKind.WARN)
                            }
                            td("cell-actions") { iconAction("/admin/invites/${invite.id}/revoke", Icon.DELETE, "Revoke invite for ${invite.username}", danger = true) }
                        }
                    }
                }
            }
        }
        card("Invite someone", classes = "card") {
            p("muted") { +"Kodic does not send mail. You get a link to pass on yourself, it works once within 24 hours." }
            form(action = "/admin/invites", method = FormMethod.post, classes = "form") {
                field("username", "Username", required = true, maxLength = 32, hint = "a-z, 0-9, '.', '_' or '-'")
                field("displayName", "Display name", required = true, maxLength = 100)
                field("email", "Email (optional)", type = InputType.email, maxLength = 254)
                checkbox("emailVerified", "Email is verified", hint = "Apps may trust this address. Only tick it if you know it is right.")
                field("groups", "Groups (optional)", maxLength = 400, placeholder = "e.g. family, grafana-admins")
                checkbox("isAdmin", "Administrator")
                button(type = ButtonType.submit, classes = "button primary") { icon(Icon.LINK); +"Create invite link" }
            }
        }
    }
}

/** The edit page of one user. */
data class UserEditState(val viewer: User, val user: User, val passkeys: List<Passkey>, val now: Long)

/** Profile form, passkeys and actions for one user. */
fun FlowContent.userEditView(state: UserEditState) {
    val user = state.user
    val self = user.id == state.viewer.id
    pageTitle(user.displayName, "@${user.username}") {
        a(href = "/admin", classes = "button ghost") { +"Back to users" }
    }
    div("grid split") {
        card("Profile") {
            form(action = "/admin/users/${user.id}", method = FormMethod.post, classes = "form") {
                field("displayName", "Display name", user.displayName, required = true, maxLength = 100)
                field("email", "Email", user.email.orEmpty(), type = InputType.email, maxLength = 254)
                checkbox("emailVerified", "Email is verified", user.emailVerified, hint = "Sent to apps as email_verified.")
                field("groups", "Groups", user.groups.sorted().joinToString(", "), maxLength = 400, hint = "Separated by commas or spaces. Sent as groups claim.")
                button(type = ButtonType.submit, classes = "button primary") { +"Save" }
            }
        }
        div("column") {
            card("Access") {
                div("action-list") {
                    form(action = "/admin/users/${user.id}/passkey-link", method = FormMethod.post, classes = "action") {
                        div { p("row-title") { +"Passkey link" }; p("muted small") { +"For a lost or new device. Works once within 24 hours." } }
                        button(type = ButtonType.submit, classes = "button") { icon(Icon.LINK); +"Create" }
                    }
                    if (self.not()) {
                        val (path, text, iconName) = if (user.disabled) Triple("enable", "Enable", Icon.CHECK) else Triple("disable", "Disable", Icon.BLOCK)
                        form(action = "/admin/users/${user.id}/$path", method = FormMethod.post, classes = "action") {
                            div {
                                p("row-title") { +"$text account" }
                                p("muted small") { +(if (user.disabled) "The user can sign in again." else "Ends all sessions, apps get no new tokens.") }
                            }
                            button(type = ButtonType.submit, classes = "button") { icon(iconName); +text }
                        }
                        details("action danger-zone") {
                            summary("button danger") { icon(Icon.DELETE); +"Delete account" }
                            form(action = "/admin/users/${user.id}/delete", method = FormMethod.post) {
                                p("muted small") { +"Deletes the account with all passkeys and sessions. This cannot be undone." }
                                button(type = ButtonType.submit, classes = "button danger") { +"Delete ${user.username} for good" }
                            }
                        }
                    } else p("muted small") { +"You cannot disable or delete your own account." }
                }
            }
            card("Passkeys") {
                if (state.passkeys.isEmpty()) p("muted") { +"No passkey." }
                ul("rows") { state.passkeys.forEach { li { passkeyRow(it, state.now, editable = false) } } }
            }
        }
    }
}

/** A freshly created invite or passkey link, shown once. */
data class LinkState(val viewer: User, val title: String, val url: String, val username: String, val expiresAt: Long, val details: List<Pair<String, String>>, val now: Long)

/** Shows the link with a copy button and what it does. */
fun FlowContent.linkView(state: LinkState) {
    pageTitle(state.title, "Works once, valid until ${shortTime(state.expiresAt, state.now)}.") {
        a(href = "/admin", classes = "button ghost") { +"Back to users" }
    }
    card(classes = "card narrow") {
        div("copy-field") {
            input(type = InputType.text) {
                id = "link"
                value = state.url
                readonly = true
                attributes["aria-label"] = "Link"
            }
            button(type = ButtonType.button, classes = "button") {
                attributes["data-copy"] = "link"
                icon(Icon.CONTENT_COPY)
                span { +"Copy" }
            }
        }
        p("muted") { +"Send this link to ${state.username} yourself, for example by message. Kodic does not send mail. The link is shown only now, Kodic keeps just a fingerprint of it." }
        ul("facts") {
            state.details.forEach { (key, value) -> li { span("muted") { +key }; span { +value } } }
        }
    }
}

/** The configured apps, read only. */
data class AppsState(val viewer: User, val clients: List<ClientConfig>, val sendingPkce: Set<String>)

/** Clients from the config with PKCE state and the hint when a client could do PKCE. */
fun FlowContent.appsView(state: AppsState) {
    pageTitle("Apps", "Configured in config.json. Changes need a restart.")
    adminTabs("apps")
    card(classes = "card table-card") {
        table("table") {
            thead { tr { listOf("App", "Client ID", "Type", "PKCE", "Allowed groups", "Redirect URIs").forEach { th { attributes["scope"] = "col"; +it } } } }
            tbody {
                state.clients.forEach { client ->
                    tr {
                        td { attributes["data-label"] = "App"; p("row-title") { +client.name } }
                        td { attributes["data-label"] = "Client ID"; code { +client.id } }
                        td { attributes["data-label"] = "Type"; +(if (client.isPublic) "public" else "confidential") }
                        td {
                            attributes["data-label"] = "PKCE"
                            if (client.pkce) badge("required", BadgeKind.OK) else {
                                badge("optional", BadgeKind.MUTED)
                                if (client.id in state.sendingPkce) div("hint") { icon(Icon.INFO_FILLED, 16); span { +"This app sends PKCE. Set \"pkce\": true." } }
                            }
                        }
                        td {
                            attributes["data-label"] = "Allowed groups"
                            if (client.allowedGroups.isEmpty()) span("muted") { +"everyone" } else div("chips") { client.allowedGroups.forEach { chip(it) } }
                        }
                        td { attributes["data-label"] = "Redirect URIs"; client.redirectUris.forEach { div { code { +it } } } }
                    }
                }
            }
        }
        if (state.clients.isEmpty()) p("muted") { +"No apps yet. Add them to clients in config.json." }
    }
}

// ---------------------------------------------------------------- activity

/** Time spans of the activity filter. */
enum class Period(val key: String, val label: String, val millis: Long?) {
    DAY("24h", "Last 24 hours", 86_400_000L),
    WEEK("7d", "Last 7 days", 7 * 86_400_000L),
    MONTH("30d", "Last 30 days", 30 * 86_400_000L),
    ALL("90d", "Last 90 days", null)
}

/** The activity page: filter values, the page of entries and the lists for the selects. */
data class ActivityState(
    val viewer: User,
    val page: AuditPage,
    val user: String?,
    val category: AuditCategory?,
    val app: String?,
    val period: Period,
    val usernames: List<String>,
    val apps: List<String>,
    val now: Long
) {
    /** The query string for [page] with the current filter. */
    fun link(page: Int): String {
        val parameters = listOfNotNull(
            user?.let { "user" to it }, category?.let { "event" to it.name.lowercase() }, app?.let { "app" to it },
            "period" to period.key, "page" to page.toString()
        )
        return "/admin/activity?" + parameters.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, Charsets.UTF_8)}" }
    }
}

/** Filter form and the list of entries, grouped by day. */
fun FlowContent.activityView(state: ActivityState) {
    pageTitle("Activity", "Sign-ins, passkeys, admin actions, key changes and problems. Kept for 90 days.")
    card(classes = "card") {
        form(action = "/admin/activity", method = FormMethod.get, classes = "filters") {
            selectField("user", "User", listOf("" to "All users") + state.usernames.map { it to it }, state.user.orEmpty())
            selectField("event", "Event", listOf("" to "All events") + AuditCategory.entries.map { it.name.lowercase() to it.label }, state.category?.name?.lowercase().orEmpty())
            selectField("app", "App", listOf("" to "All apps") + state.apps.map { it to it }, state.app.orEmpty())
            selectField("period", "Period", Period.entries.map { it.key to it.label }, state.period.key)
            button(type = ButtonType.submit, classes = "button primary") { icon(Icon.FILTER_LIST); +"Apply" }
            p("muted small filters-note") { +"Filters are part of the link, so a view can be shared." }
        }
    }
    card(classes = "card") {
        if (state.page.entries.isEmpty()) p("muted") { +"No events for this filter." }
        val byDay = state.page.entries.groupBy { dayLabel(it.millis, state.now) }
        div("days") {
            byDay.forEach { (day, entries) ->
                p("day") { +day }
                ul("rows") { entries.forEach { li { eventRow(it, state.now, showUser = true) } } }
            }
        }
        div("pager") {
            val from = state.page.page * state.page.pageSize
            span("muted") { +"Showing ${if (state.page.total == 0) 0 else from + 1} to ${from + state.page.entries.size} of ${state.page.total}" }
            div("pager-links") {
                if (state.page.page > 0) a(href = state.link(state.page.page - 1), classes = "button ghost") { +"Newer" }
                if (state.page.hasOlder) a(href = state.link(state.page.page + 1), classes = "button ghost") { +"Older"; icon(Icon.CHEVRON_RIGHT, 18) }
            }
        }
    }
}

private fun FlowContent.selectField(name: String, caption: String, options: List<Pair<String, String>>, selected: String) {
    label("field") {
        span("field-label") { +caption }
        select {
            this.name = name
            options.forEach { (value, text) ->
                option {
                    this.value = value
                    if (value == selected) this.selected = true
                    +text
                }
            }
        }
    }
}
