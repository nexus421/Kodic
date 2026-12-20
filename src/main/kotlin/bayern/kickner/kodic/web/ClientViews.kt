package bayern.kickner.kodic.web

import bayern.kickner.kodic.oidc.Client
import bayern.kickner.kodic.oidc.MAX_CLIENT_NAME
import bayern.kickner.kodic.oidc.SUPPORTED_SCOPES
import bayern.kickner.kodic.user.User
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.FormMethod
import kotlinx.html.InputType
import kotlinx.html.a
import kotlinx.html.b
import kotlinx.html.button
import kotlinx.html.code
import kotlinx.html.details
import kotlinx.html.div
import kotlinx.html.form
import kotlinx.html.h2
import kotlinx.html.h3
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.li
import kotlinx.html.p
import kotlinx.html.span
import kotlinx.html.summary
import kotlinx.html.table
import kotlinx.html.tbody
import kotlinx.html.td
import kotlinx.html.textArea
import kotlinx.html.th
import kotlinx.html.thead
import kotlinx.html.tr
import kotlinx.html.ul
import java.time.ZonedDateTime

/** The example app in every hint: Kodic's sister project. */
private const val EXAMPLE_REDIRECT_URI = "https://dirl.example.com/auth/callback"

// ---------------------------------------------------------------- list

/** The app list. */
data class AppListState(val viewer: User, val clients: List<Client>, val now: ZonedDateTime)

/** Every app with type, who may sign in and the last sign-in. */
fun FlowContent.appListView(state: AppListState) {
    pageTitle("Apps", appCount(state.clients.size)) {
        a(href = "/admin/apps/new", classes = "button primary") { icon(Icon.ADD); +"Add app" }
    }
    adminTabs("apps")
    if (state.clients.isEmpty()) {
        card(classes = "card empty") {
            span("tile") { icon(Icon.APPS) }
            h2 { +"No apps yet" }
            p("muted") { +"Add the first app that should sign in with Kodic, for example Dirl. It takes four questions." }
            a(href = "/admin/apps/new", classes = "button primary") { icon(Icon.ADD); +"Add app" }
        }
        return
    }
    card(classes = "card table-card") {
        table("table") {
            thead { tr { listOf("App", "Runs", "Who can sign in", "Last sign-in", "").forEach { th { attributes["scope"] = "col"; +it } } } }
            tbody {
                state.clients.forEach { client ->
                    tr {
                        td {
                            attributes["data-label"] = "App"
                            a(href = "/admin/apps/${client.id}", classes = "who-cell plain") {
                                span("tile") { icon(Icon.APPS) }
                                div { p("row-title") { +client.name }; code { +client.id } }
                            }
                        }
                        td { attributes["data-label"] = "Runs"; badge(runsLabel(client), BadgeKind.MUTED) }
                        td { attributes["data-label"] = "Who can sign in"; whoCanSignIn(client) }
                        td { attributes["data-label"] = "Last sign-in"; +(client.lastSignInAt?.let { shortTime(it, state.now) } ?: "never") }
                        td("cell-actions") {
                            a(href = "/admin/apps/${client.id}", classes = "icon-button") {
                                attributes["aria-label"] = "Edit ${client.name}"
                                attributes["title"] = "Edit"
                                icon(Icon.EDIT, 20)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun appCount(count: Int) = if (count == 1) "1 app signs in with Kodic." else "$count apps sign in with Kodic."

private fun runsLabel(client: Client) = if (client.isPublic) "browser or phone" else "own server"

private fun FlowContent.whoCanSignIn(client: Client) {
    if (client.allowedGroups.isEmpty()) span("muted") { +"everyone" } else div("chips") { client.allowedGroups.forEach { chip(it) } }
}

// ---------------------------------------------------------------- form

/**
 * The form for a new app ([client] `null`) or the edit page of [client].
 *
 * @property sendsPkce The app sent a PKCE challenge although PKCE is optional for it.
 */
data class AppFormState(
    val viewer: User,
    val client: Client?,
    val form: AppForm,
    val knownGroups: List<String>,
    val sendsPkce: Boolean,
    val issuer: String,
    val now: ZonedDateTime
)

/** Four numbered questions for a new app, or the settings plus connection values of an existing one. */
fun FlowContent.appFormView(state: AppFormState) {
    val client = state.client
    if (client == null) newAppView(state) else editAppView(state, client)
}

private fun FlowContent.newAppView(state: AppFormState) {
    val form = state.form
    pageTitle("Add an app", "Four questions, then Kodic shows you everything the app needs.") {
        a(href = "/admin/apps", classes = "button ghost") { +"Cancel" }
    }
    div("grid side") {
        card {
            confirmedForm("/admin/apps") {
                step(1, "What is the app called?") {
                    textField("name", "Name", form.name, required = true, maxLength = MAX_CLIENT_NAME, placeholder = "e.g. Dirl", hint = "Shown on the sign-in page as “Sign in to Dirl”.")
                }
                step(2, "Where does it run?") {
                    div("choices") {
                        choice("runs", "server", form.confidential, "On its own server", "Most self-hosted apps, Dirl for example. Gets a client secret.")
                        choice("runs", "browser", form.confidential.not(), "Only in the browser or on a phone", "Single page and mobile apps. They cannot keep a secret, so Kodic always requires PKCE.")
                    }
                    span("field-hint") { +"Not sure? Choose “On its own server”. If the app has a field for a client secret, that is right." }
                }
                step(3, "Where should Kodic send people back to?") {
                    redirectFields(form)
                }
                step(4, "Who may sign in?") {
                    accessFields(state)
                    alwaysPasskeyField(form)
                }
                div("step") {
                    span {}
                    div("step-body") {
                        submitWithPasskey("Create app")
                    }
                }
            }
        }
        div("column") {
            card("What happens next") {
                ul("help") {
                    li { +"Kodic creates a client ID and, for apps with their own server, a secret." }
                    li { +"The next page lists every value the app asks for, each with a copy button." }
                    li { +"The secret is shown "; b { +"only once" }; +". Keep the settings of the app open in a second tab." }
                }
            }
            card("Where do I find the redirect URI?") {
                p("muted") { +"The app names it in its documentation or OIDC settings, often as callback URL. Dirl uses its public address plus /auth/callback:" }
                code { +EXAMPLE_REDIRECT_URI }
            }
        }
    }
}

private fun FlowContent.editAppView(state: AppFormState, client: Client) {
    val form = state.form
    val subtitle = "Runs ${if (client.isPublic) "in the browser or on a phone" else "on its own server"} · last sign-in " +
        (client.lastSignInAt?.let { shortTime(it, state.now) } ?: "never")
    pageTitle(client.name, subtitle) {
        a(href = "/admin/apps", classes = "button ghost") { +"Back to apps" }
    }
    adminTabs("apps")
    div("grid split") {
        card("Settings") {
            confirmedForm("/admin/apps/${client.id}") {
                textField("name", "Name", form.name, required = true, maxLength = MAX_CLIENT_NAME, hint = "Shown on the sign-in page.")
                redirectFields(form)
                fieldSetLike("Who may sign in?") { accessFields(state) }
                alwaysPasskeyField(form)
                if (client.isPublic.not()) {
                    details("more") {
                        if (form.pkce.not()) attributes["open"] = "open"
                        summary { +"Advanced" }
                        label("check") {
                            input(type = InputType.checkBox, name = "pkceOptional") {
                                value = "true"
                                checked = form.pkce.not()
                            }
                            span {
                                +"This app cannot do PKCE"
                                span("field-hint") { +"Only for old apps. PKCE protects the sign-in against stolen codes, leave it on when in doubt." }
                            }
                        }
                        if (state.sendsPkce && form.pkce.not()) div("hint") { icon(Icon.INFO_FILLED, 16); span { +"This app sends PKCE. Untick the box." } }
                    }
                }
                submitWithPasskey("Save changes")
            }
        }
        div("column") {
            card("Connection") {
                div("kv") {
                    copyField("client-id", "Client ID", client.id)
                    div("field") {
                        span("field-label") { +"Client secret" }
                        p("muted small") {
                            +(if (client.isPublic) "None. The app runs in the browser or on a phone and signs in with PKCE."
                            else "Hidden. Kodic showed it once and keeps only a fingerprint.")
                        }
                    }
                    copyField("issuer", "Issuer", state.issuer)
                    copyField("discovery", "Discovery URL", discoveryUrl(state.issuer))
                    details("more") {
                        summary { +"All values for the app" }
                        div("kv") { endpointFields(state.issuer) }
                        settingFacts(client)
                    }
                }
            }
            if (client.isPublic.not()) {
                card("New secret") {
                    p("muted") { +"For a lost or leaked secret. The old one stops working at once, ${client.name} cannot sign anyone in until you enter the new one there." }
                    confirmedForm("/admin/apps/${client.id}/secret") { submitWithPasskey("Create new secret", primary = false) }
                }
            }
            card(classes = "card danger-zone") {
                details {
                    summary("action") {
                        div { h2 { +"Delete app" }; p("muted small") { +"Nobody can sign in to ${client.name} with Kodic any more." } }
                        span("button danger") { icon(Icon.DELETE); +"Delete" }
                    }
                    confirmedForm("/admin/apps/${client.id}/delete") {
                        p("muted small") { +"Open sign-ins of ${client.name} end at once. This cannot be undone." }
                        submitWithPasskey("Delete ${client.name} for good", primary = false, danger = true)
                    }
                }
            }
        }
    }
}

/** Redirect URIs and, folded away, the addresses after sign-out. */
private fun FlowContent.redirectFields(form: AppForm) {
    textAreaField(
        "redirectUris", "Redirect URI", form.redirectUris, required = true, placeholder = EXAMPLE_REDIRECT_URI,
        hint = "The app shows it in its OIDC settings, often called callback URL. One per line, it must match exactly."
    )
    details("more") {
        if (form.postLogoutRedirectUris.isNotBlank()) attributes["open"] = "open"
        summary { +"Address after sign-out (optional)" }
        textAreaField("postLogoutRedirectUris", "Post logout redirect URI", form.postLogoutRedirectUris, placeholder = "https://dirl.example.com/", hint = "Where Kodic may send people after they signed out. One per line.")
    }
}

/** Everyone or only members of chosen groups. Groups are picked, never typed. */
private fun FlowContent.accessFields(state: AppFormState) {
    val form = state.form
    val noGroups = state.knownGroups.isEmpty()
    div("radios") {
        label("check") {
            input(type = InputType.radio, name = "access") { value = "everyone"; checked = form.restricted.not() }
            span { +"Everyone with a Kodic account" }
        }
        label("check") {
            input(type = InputType.radio, name = "access") { value = "groups"; checked = form.restricted; disabled = noGroups }
            span { +"Only members of these groups" }
        }
    }
    if (noGroups) span("field-hint") { +"No groups yet. Give users groups on the Users tab to limit an app to them." }
    else div("picks indent") {
        state.knownGroups.forEach { group ->
            label("pick") {
                input(type = InputType.checkBox, name = "groups") { value = group; checked = group in form.groups }
                span { +group }
            }
        }
    }
}

/** The switch for sensitive apps. The hint names the limit: Kodic cannot end the session the app keeps itself. */
private fun FlowContent.alwaysPasskeyField(form: AppForm) {
    label("check") {
        input(type = InputType.checkBox, name = "alwaysPasskey") { value = "true"; checked = form.alwaysPasskey }
        span {
            +"Always ask for the passkey"
            span("field-hint") { +"For sensitive apps. Being signed in to Kodic is not enough, every sign-in to this app needs the passkey again. How long you then stay signed in is up to the app." }
        }
    }
}

// ---------------------------------------------------------------- secret, shown once

/** The values for the app right after it was created or got a new secret. [secret] is `null` for public apps. */
data class AppSecretState(val viewer: User, val client: Client, val secret: String?, val renewed: Boolean, val issuer: String)

/** Everything the app needs, the secret highlighted and gone once the page is left. */
fun FlowContent.appSecretView(state: AppSecretState) {
    val client = state.client
    val secret = state.secret
    if (secret != null) banner("Copy the client secret now. Kodic shows it only on this page.", BadgeKind.WARN)
    if (state.renewed) pageTitle("New secret for ${client.name}", "The old secret no longer works. Enter the new one in ${client.name}.")
    else pageTitle("${client.name} is ready", "Enter these values in the OIDC settings of ${client.name}.")
    div("grid split") {
        div("column") {
            card("1. Credentials") {
                div("kv") {
                    copyField("client-id", "Client ID", client.id)
                    if (secret != null) copyField("client-secret", "Client secret", secret, tag = "shown once", secret = true, hint = "Kodic keeps only a fingerprint. If it gets lost, create a new one on the page of the app.")
                    else p("muted small") { +"No secret: the app runs in the browser or on a phone and signs in with PKCE." }
                }
            }
            card("2. Addresses") {
                div("kv") {
                    p("muted small") { +"Most apps need only one of these two." }
                    copyField("issuer", "Issuer", state.issuer, hint = "Dirl asks for this one. Copy it exactly, without a slash at the end.")
                    copyField("discovery", "Discovery URL", discoveryUrl(state.issuer), hint = "Also called OpenID configuration or auto discovery URL.")
                    details("more") {
                        summary { +"Single addresses, if the app asks for them" }
                        div("kv") { endpointFields(state.issuer) }
                    }
                }
            }
        }
        div("column") {
            card("3. Other settings") {
                p("muted small") { +"Most apps fill these in themselves. Check them if the sign-in fails." }
                settingFacts(client)
            }
            card("Test it") {
                p("muted") { +"Save the values in ${client.name}, then sign in there with Kodic. Every sign-in shows up under Activity." }
            }
        }
    }
    card(classes = "card done") {
        if (secret != null) label("check") {
            input(type = InputType.checkBox) { id = "stored" }
            span { +"I have stored the secret in ${client.name} or a password manager" }
        }
        a(href = "/admin/apps/${client.id}", classes = "button primary") { +"Done" }
    }
}

// ---------------------------------------------------------------- parts

private fun discoveryUrl(issuer: String) = "$issuer/.well-known/openid-configuration"

private fun FlowContent.endpointFields(issuer: String) {
    listOf(
        "authorize" to ("Authorization URL" to "$issuer/authorize"),
        "token" to ("Token URL" to "$issuer/token"),
        "userinfo" to ("Userinfo URL" to "$issuer/userinfo"),
        "logout" to ("Sign-out URL" to "$issuer/logout"),
        "jwks" to ("JWKS URL" to "$issuer/jwks")
    ).forEach { (id, pair) -> copyField(id, pair.first, pair.second) }
}

private fun FlowContent.settingFacts(client: Client) {
    val facts = listOf(
        "Scopes" to SUPPORTED_SCOPES.joinToString(" "),
        "Client authentication" to if (client.isPublic) "none" else "client_secret_basic, client_secret_post",
        "PKCE" to if (client.pkce) "S256 (required)" else "S256 (optional)",
        "Username claim" to "preferred_username",
        "Groups claim" to "groups"
    ) + client.redirectUris.map { "Redirect URI" to it }
    ul("facts") { facts.forEach { (key, value) -> li { span("muted") { +key }; code { +value } } } }
}

private fun FlowContent.step(number: Int, heading: String, content: FlowContent.() -> Unit) {
    div("step") {
        span("step-no") { attributes["aria-hidden"] = "true"; +number.toString() }
        h3 { +heading }
        div("step-body") { content() }
    }
}

private fun FlowContent.fieldSetLike(caption: String, content: FlowContent.() -> Unit) {
    div("field") {
        span("field-label") { +caption }
        content()
    }
}

private fun FlowContent.choice(name: String, value: String, checked: Boolean, title: String, text: String) {
    label("choice") {
        input(type = InputType.radio, name = name) {
            this.value = value
            this.checked = checked
        }
        span { b { +title }; span { +text } }
    }
}

private fun FlowContent.textField(name: String, caption: String, value: String, required: Boolean = false, maxLength: Int = 100, placeholder: String? = null, hint: String? = null) {
    field(name, caption, value, required = required, maxLength = maxLength, placeholder = placeholder, hint = hint)
}

private fun FlowContent.textAreaField(name: String, caption: String, value: String, required: Boolean = false, placeholder: String? = null, hint: String? = null) {
    label("field") {
        span("field-label") { +caption }
        textArea {
            this.name = name
            id = name
            this.required = required
            attributes["rows"] = "2"
            attributes["maxlength"] = "4000"
            attributes["spellcheck"] = "false"
            if (placeholder != null) attributes["placeholder"] = placeholder
            +value
        }
        if (hint != null) span("field-hint") { +hint }
    }
}

/** A read-only value with a copy button. [secret] marks the one value that is shown only once. */
private fun FlowContent.copyField(id: String, caption: String, value: String, tag: String? = null, secret: Boolean = false, hint: String? = null) {
    div("field") {
        label("field-label") {
            htmlFor = id
            span { +caption }
            if (tag != null) span(if (secret) "tag warn" else "tag") { +tag }
        }
        div(if (secret) "copy-field secret" else "copy-field") {
            input(type = InputType.text) {
                this.id = id
                this.value = value
                readonly = true
                attributes["spellcheck"] = "false"
            }
            button(type = ButtonType.button, classes = "button") {
                attributes["data-copy"] = id
                attributes["aria-label"] = "Copy $caption"
                icon(Icon.CONTENT_COPY)
                span { +"Copy" }
            }
        }
        if (hint != null) span("field-hint") { +hint }
    }
}
