package bayern.kickner.kodic.web

import bayern.kickner.kodic.appVersion
import bayern.kickner.kodic.security.sha256Hex
import bayern.kickner.kodic.user.User
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.html.respondHtml
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.id
import kotlinx.html.FlowOrPhrasingContent
import kotlinx.html.FormMethod
import kotlinx.html.HEAD
import kotlinx.html.InputType
import kotlinx.html.MAIN
import kotlinx.html.a
import kotlinx.html.body
import kotlinx.html.button
import kotlinx.html.div
import kotlinx.html.footer
import kotlinx.html.fieldSet
import kotlinx.html.form
import kotlinx.html.h1
import kotlinx.html.h2
import kotlinx.html.head
import kotlinx.html.header
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.legend
import kotlinx.html.link
import kotlinx.html.main
import kotlinx.html.meta
import kotlinx.html.nav
import kotlinx.html.p
import kotlinx.html.script
import kotlinx.html.section
import kotlinx.html.span
import kotlinx.html.title
import kotlinx.html.visit
import java.util.concurrent.ConcurrentHashMap

/** Fixed notices shown after a redirect. A code in the URL selects one, so no text can be injected via links. */
private val notices = mapOf(
    "passkey-added" to "Passkey added.",
    "passkey-renamed" to "Passkey renamed.",
    "passkey-removed" to "Passkey removed. You are signed out everywhere else.",
    "last-passkey" to "The last passkey of an account cannot be removed.",
    "logged-out" to "You are signed out.",
    "user-updated" to "User updated.",
    "user-disabled" to "User disabled. All sessions of the user were ended.",
    "user-enabled" to "User enabled.",
    "user-deleted" to "User deleted.",
    "admin-granted" to "The user is an admin now.",
    "admin-revoked" to "The user is no admin any more.",
    "invite-revoked" to "Invite revoked.",
    "invite-not-found" to "Invite not found. It was used, revoked or has expired.",
    "app-updated" to "App saved.",
    "app-deleted" to "App deleted. Nobody can sign in to it with Kodic any more.",
    "app-not-found" to "App not found."
)

/** Text for a notice code, `null` for unknown codes. */
fun noticeText(code: String?): String? = code?.let { notices[it] }

/** The pages of the signed-in area, for the navigation. */
enum class Section(val path: String, val title: String, val icon: Icon, val adminOnly: Boolean) {
    ACCOUNT("/account", "Account", Icon.PERSON, false),
    ADMIN("/admin", "Admin", Icon.ADMIN_PANEL_SETTINGS, true),
    ACTIVITY("/admin/activity", "Activity", Icon.HISTORY, true)
}

/** Kind of a badge, mapped to a colour. Green and red stay reserved for status. */
enum class BadgeKind(val css: String) { OK("ok"), BAD("bad"), WARN("warn"), BRAND("brand"), MUTED("muted") }

/**
 * Path of a file under `/static/` with the start of its SHA-256 as query. Static files are cached for an hour, changed
 * content gets a new address, so browsers load the new stylesheet and script right after an update. The sign-in page
 * uses these addresses too, so neither version nor build time may be in them.
 */
internal fun staticUrl(file: String) = "/static/$file?v=${staticHashes.computeIfAbsent(file, ::staticHash)}"

/** Hashes of the static files by name, they never change while Kodic runs. */
private val staticHashes = ConcurrentHashMap<String, String>()

private fun staticHash(file: String): String {
    val stream = checkNotNull(Section::class.java.getResourceAsStream("/static/$file")) { "No static file $file" }
    return sha256Hex(stream.use { it.readBytes() }).take(12)
}

private fun HEAD.common(title: String) {
    meta(charset = "utf-8")
    meta(name = "viewport", content = "width=device-width, initial-scale=1, viewport-fit=cover")
    meta(name = "color-scheme", content = "dark")
    meta(name = "theme-color", content = "#04060F")
    title("$title · $WORDMARK")
    link(rel = "icon", href = staticUrl("favicon.svg")) { attributes["type"] = "image/svg+xml" }
    link(rel = "apple-touch-icon", href = staticUrl("apple-touch-icon.png"))
    link(rel = "stylesheet", href = staticUrl("kodic.css"))
    script(src = staticUrl("kodic.js")) { defer = true }
}

/** Stars that twinkle each on its own. kodic.css places exactly this many with `:nth-child`. */
private const val TWINKLES = 14

/** Stars that flash as a small cross of light now and then. kodic.css places exactly this many. */
private const val GLINTS = 6

/**
 * A page of the sign-in flow (login, invite, setup, logout, messages): the horizon scene with the animated
 * wordmark. [content] fills the centre. `data-state` drives every animation, `kodic.js` changes it.
 */
suspend fun ApplicationCall.respondAuthPage(
    title: String,
    status: HttpStatusCode = HttpStatusCode.OK,
    content: MAIN.() -> Unit
) = respondHtml(status) {
    head { common(title) }
    body("auth") {
        div("scene") {
            attributes["data-state"] = "idle"
            // Layers from back to front: sky, the sun of the orb, planet, content. The planet stays outside the sky
            // so the sun can rise from behind the horizon, see `.sun` in kodic.css.
            div("sky") {
                attributes["aria-hidden"] = "true"
                div("stars") {}
                div("twinkles") { repeat(TWINKLES) { span {} } }
                div("glints") { repeat(GLINTS) { span {} } }
                div("dawn") {}
            }
            div("planet") {
                attributes["aria-hidden"] = "true"
                div("rim") {}
            }
            header("brand") { wordmark(animated = true) }
            main("stage") { content() }
            footer("foot") {
                span { +"Lost your passkey? Ask your admin for a link." }
            }
        }
    }
}

/** A page that only shows [message], in the sign-in layout. */
suspend fun ApplicationCall.respondMessage(title: String, message: String, status: HttpStatusCode, linkText: String? = null, linkHref: String? = null) =
    respondAuthPage(title, status) {
        div("stack") {
            kodicH1(title)
            p("lead") { +message }
            if (linkText != null && linkHref != null) a(href = linkHref, classes = "button ghost") { +linkText }
        }
    }

/**
 * A page of the signed-in area: top bar with wordmark, navigation and account, static horizon in the background.
 * On phones the navigation moves to a tab bar at the bottom. Only these pages name the version, in the footer: it is
 * nobody's business before the sign-in.
 */
suspend fun ApplicationCall.respondAppPage(
    title: String,
    user: User,
    section: Section,
    status: HttpStatusCode = HttpStatusCode.OK,
    notice: String? = null,
    error: String? = null,
    content: MAIN.() -> Unit
) = respondHtml(status) {
    head { common(title) }
    body("app") {
        div("backdrop") { attributes["aria-hidden"] = "true"; div("planet") {} }
        header("topbar") {
            a(href = "/account", classes = "home") { attributes["aria-label"] = "$WORDMARK home"; wordmark(animated = false) }
            nav("nav") {
                attributes["aria-label"] = "Main"
                Section.entries.filter { it.adminOnly.not() || user.isAdmin }.forEach { item ->
                    a(href = item.path, classes = "nav-item") {
                        if (item == section) attributes["aria-current"] = "page"
                        icon(item.icon)
                        span { +item.title }
                    }
                }
            }
            div("who") {
                avatar(user)
                span("who-name") { +user.displayName }
                form(action = "/logout", method = FormMethod.post, classes = "inline") {
                    iconButton(Icon.LOGOUT, "Sign out")
                }
            }
        }
        main("page") {
            if (notice != null) banner(notice, BadgeKind.OK)
            if (error != null) banner(error, BadgeKind.BAD)
            content()
        }
        footer("version") { +"Kodic ${appVersion(browserZone())}" }
    }
}

/** The page heading with an optional subtitle and an action area on the right. */
fun FlowContent.pageTitle(title: String, subtitle: String? = null, actions: (FlowContent.() -> Unit)? = null) {
    div("page-title") {
        div {
            kodicH1(title)
            if (subtitle != null) p("muted") { +subtitle }
        }
        if (actions != null) div("actions") { actions() }
    }
}

/** A card with an optional heading. */
fun FlowContent.card(heading: String? = null, classes: String = "card", content: FlowContent.() -> Unit) {
    section(classes) {
        if (heading != null) h2 { +heading }
        content()
    }
}

/** A coloured notice line at the top of a page. */
fun FlowContent.banner(text: String, kind: BadgeKind) {
    div("banner ${kind.css}") {
        attributes["role"] = if (kind == BadgeKind.BAD) "alert" else "status"
        icon(
            when (kind) {
                BadgeKind.BAD -> Icon.ERROR_FILLED
                BadgeKind.WARN -> Icon.WARNING_FILLED
                BadgeKind.BRAND, BadgeKind.MUTED -> Icon.INFO_FILLED
                BadgeKind.OK -> Icon.CHECK_CIRCLE_FILLED
            }
        )
        span { +text }
    }
}

/** A small rounded label. */
fun FlowOrPhrasingContent.badge(text: String, kind: BadgeKind) {
    span("badge ${kind.css}") { +text }
}

/** A group name or similar token. */
fun FlowOrPhrasingContent.chip(text: String) {
    span("chip") { +text }
}

/**
 * Initials of [user] in a circle with the brand ring. The colour comes from the user ID, so it stays stable. The size
 * is a CSS class, [large] for the profile: the CSP forbids style attributes.
 */
fun FlowOrPhrasingContent.avatar(user: User, large: Boolean = false) {
    val initials = user.displayName.split(' ', '-', '.').filter { it.isNotBlank() }.take(2).joinToString("") { it.first().uppercase() }
        .ifEmpty { user.username.take(2).uppercase() }
    span(if (large) "avatar large" else "avatar") {
        attributes["aria-hidden"] = "true"
        attributes["data-hue"] = (user.id.hashCode().mod(6)).toString()
        span { +initials }
    }
}

/** A submit button with only an icon, named by [label] for screen readers and as tooltip. */
fun FlowContent.iconButton(icon: Icon, label: String, danger: Boolean = false) {
    button(type = ButtonType.submit, classes = if (danger) "icon-button danger" else "icon-button") {
        attributes["aria-label"] = label
        attributes["title"] = label
        icon(icon, 20)
    }
}

/** A single form with one icon button that posts to [action]. */
fun FlowContent.iconAction(action: String, icon: Icon, label: String, danger: Boolean = false) {
    form(action = action, method = FormMethod.post, classes = "inline") { iconButton(icon, label, danger) }
}

/** A labelled text input. */
fun FlowContent.field(
    name: String,
    caption: String,
    value: String = "",
    type: InputType = InputType.text,
    required: Boolean = false,
    maxLength: Int = 100,
    placeholder: String? = null,
    hint: String? = null,
    autocomplete: String? = null
) {
    label("field") {
        span("field-label") { +caption }
        input(type = type, name = name) {
            id = name
            this.value = value
            this.required = required
            attributes["maxlength"] = maxLength.toString()
            if (placeholder != null) attributes["placeholder"] = placeholder
            attributes["autocomplete"] = autocomplete ?: "off"
        }
        if (hint != null) span("field-hint") { +hint }
    }
}

/** A labelled checkbox. */
fun FlowContent.checkbox(name: String, caption: String, checked: Boolean = false, hint: String? = null) {
    label("check") {
        input(type = InputType.checkBox, name = name) {
            value = "true"
            this.checked = checked
        }
        span {
            +caption
            if (hint != null) span("field-hint") { +hint }
        }
    }
}

/**
 * Group choice as checkboxes over the [known] groups, never as free text, so a typo cannot quietly lock someone out
 * or let someone in. With [allowNew] a single extra field creates a group that does not exist yet.
 */
fun FlowContent.groupPicker(known: List<String>, selected: Set<String>, caption: String, hint: String? = null, allowNew: Boolean = true) {
    fieldSet("field picker") {
        legend("field-label") { +caption }
        if (known.isEmpty()) span("field-hint") { +"No groups yet." }
        else div("picks") {
            known.forEach { group ->
                label("pick") {
                    input(type = InputType.checkBox, name = "groups") {
                        value = group
                        checked = group in selected
                    }
                    span { +group }
                }
            }
        }
        if (allowNew) field("newGroup", "New group", maxLength = 40, hint = "Only to create a group that does not exist yet. a-z, 0-9, '.', '_' or '-'.")
        if (hint != null) span("field-hint") { +hint }
    }
}

/** The page heading in the shared style. */
fun FlowContent.kodicH1(text: String) {
    h1("title") { +text }
}

/** The wordmark as text, for labels and wherever the brand is written out. */
const val WORDMARK = "µkodic."

/**
 * The wordmark "µkodic." as inline SVG: a small raised µ in the brand colour, then "kodic" with the dot in the brand
 * colour. [animated] draws "kodic." with a stroke first and fills it afterwards, then the µ rises into its place, as
 * on the sign-in pages.
 */
fun FlowOrPhrasingContent.wordmark(animated: Boolean) {
    val svgAttributes = mapOf(
        "class" to if (animated) "wordmark animated" else "wordmark",
        "viewBox" to "0 0 120 34",
        "role" to "img",
        "aria-label" to WORDMARK
    )
    SvgTag("svg", consumer, svgAttributes).visit {
        SvgTag("defs", consumer, emptyMap()).visit {
            SvgTag("linearGradient", consumer, mapOf("id" to "wm-gradient", "x1" to "0", "y1" to "0", "x2" to "1", "y2" to "0")).visit {
                SvgTag("stop", consumer, mapOf("offset" to "0", "stop-color" to "#22D3EE")).visit {}
                SvgTag("stop", consumer, mapOf("offset" to "1", "stop-color" to "#8B5CF6")).visit {}
            }
        }
        SvgTag("text", consumer, mapOf("class" to "wm-fill wm-mu", "x" to "1", "y" to "16")).visit { +"µ" }
        SvgTag("text", consumer, mapOf("class" to "wm-fill", "x" to "10", "y" to "26")).visit {
            +"kodic"
            SvgTag("tspan", consumer, mapOf("class" to "wm-dot")).visit { +"." }
        }
        if (animated) SvgTag("text", consumer, mapOf("class" to "wm-draw", "x" to "10", "y" to "26")).visit { +"kodic." }
    }
}

/**
 * A form whose submit first asks for the admin's passkey. `kodic.js` gets a one-time confirmation and puts it into
 * the hidden field, the server rejects the post without it.
 */
internal fun FlowContent.confirmedForm(action: String, classes: String = "form", content: FlowContent.() -> Unit) {
    form(action = action, method = FormMethod.post, classes = classes) {
        attributes["data-confirm"] = "passkey"
        input(type = InputType.hidden, name = "confirmation") { value = "" }
        content()
        p("message") { attributes["role"] = "status"; attributes["data-message"] = "" }
    }
}

/** The submit button of a [confirmedForm] with the passkey icon and, unless [compact], a line that says so. */
internal fun FlowContent.submitWithPasskey(text: String, primary: Boolean = true, danger: Boolean = false, compact: Boolean = false) {
    val classes = when {
        danger -> "button danger"
        primary -> "button primary"
        else -> "button"
    }
    if (compact) {
        button(type = ButtonType.submit, classes = classes) { icon(Icon.PASSKEY); +text }
        return
    }
    div("submit-row") {
        button(type = ButtonType.submit, classes = classes) { icon(Icon.PASSKEY); +text }
        span("muted small") { +"You confirm with your passkey." }
    }
}
