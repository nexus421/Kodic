package bayern.kickner.kodic.web

import bayern.kickner.kodic.passkey.MAX_LABEL_LENGTH
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.id
import kotlinx.html.FormMethod
import kotlinx.html.InputType
import kotlinx.html.a
import kotlinx.html.button
import kotlinx.html.code
import kotlinx.html.div
import kotlinx.html.form
import kotlinx.html.input
import kotlinx.html.p
import kotlinx.html.span

/**
 * Texts of the passkey button per state. `kodic.js` switches between them, the server renders the idle one, so the
 * page reads right without script too.
 */
data class OrbTexts(val idle: String, val waiting: String, val success: String, val error: String)

private val loginTexts = OrbTexts("Tap to use your passkey", "Waiting for your passkey…", "Signed in", "Tap to try again")
private val registerTexts = OrbTexts("Tap to create your passkey", "Waiting for your passkey…", "Passkey created", "Tap to try again")

/**
 * The round passkey button with its state label and message line. `data-webauthn` tells `kodic.js` which ceremony
 * to run, `data-start` and `data-finish` are the server endpoints. Next to the button sits the sun that rises behind
 * the horizon on success, inside it the countdown ring of the passkey dialog and the ring that tears on an error.
 */
fun FlowContent.orb(mode: String, start: String, finish: String, label: String, texts: OrbTexts, returnPath: String? = null) {
    div("orb-wrap") {
        div("sun") { attributes["aria-hidden"] = "true" }
        button(type = ButtonType.button, classes = "orb") {
            attributes["data-webauthn"] = mode
            attributes["data-start"] = start
            attributes["data-finish"] = finish
            if (returnPath != null) attributes["data-return"] = returnPath
            attributes["aria-label"] = label
            attributes["aria-describedby"] = "orb-label message"
            span("core") {}
            span("ring") {}
            span("tear") {}
            icon(Icon.PASSKEY, 52, classes = "icon key")
            icon(Icon.CHECK, 52, classes = "icon check")
        }
    }
    div("orb-text") {
        p("orb-label") {
            id = "orb-label"
            attributes["data-idle"] = texts.idle
            attributes["data-waiting"] = texts.waiting
            attributes["data-success"] = texts.success
            attributes["data-error"] = texts.error
            +texts.idle
        }
        p("message") {
            id = "message"
            attributes["role"] = "status"
            attributes["aria-live"] = "polite"
        }
    }
}

/** The login page. [appName] is the app the user signs in to, `null` for Kodic itself. */
fun FlowContent.loginView(appName: String?, returnPath: String, notice: String?) {
    div("stack") {
        div("heading") {
            p("eyebrow") { +"Sign in to" }
            kodicH1(appName ?: "your account")
        }
        orb("login", "/login/start", "/login/finish", "Sign in with passkey", loginTexts, returnPath)
        if (notice != null) p("notice") { +notice }
    }
}

/** What the invite page shows. */
sealed interface InviteView {
    /** The first admin chooses the profile. */
    data object Setup : InviteView

    /** An invited person creates the account [username]. */
    data class NewUser(val username: String, val displayName: String) : InviteView

    /** A new passkey for the existing account [username]. */
    data class AddPasskey(val username: String) : InviteView
}

/** The page behind an invite link: a short form and the passkey button. */
fun FlowContent.inviteView(token: String, view: InviteView) {
    div("stack") {
        div("heading") {
            when (view) {
                InviteView.Setup -> {
                    p("eyebrow") { +"Welcome" }
                    kodicH1("Set up Kodic")
                    p("lead") { +"Create the first admin account and its passkey." }
                }

                is InviteView.NewUser -> {
                    p("eyebrow") { +"Welcome, ${view.displayName}" }
                    kodicH1("Create your account")
                    p("lead") { +"Your username is "; code { +view.username }; +". A passkey is all you need." }
                }

                is InviteView.AddPasskey -> {
                    p("eyebrow") { +"Account ${view.username}" }
                    kodicH1("Add a passkey")
                    p("lead") { +"Create a passkey on this device to sign in again." }
                }
            }
        }
        div("glass fields") {
            if (view == InviteView.Setup) {
                field("username", "Username", "admin", required = true, maxLength = 32, autocomplete = "username")
                field("displayName", "Display name", "Administrator", required = true, maxLength = 100, autocomplete = "name")
                field("email", "Email (optional)", type = InputType.email, maxLength = 254, autocomplete = "email")
            }
            field("label", "Name of this passkey", maxLength = MAX_LABEL_LENGTH, placeholder = "e.g. iPhone, YubiKey")
        }
        orb("register", "/invite/$token/start", "/invite/$token/finish", "Create passkey", registerTexts)
    }
}

/** Confirmation page of `GET /logout`. The hidden fields carry the app's logout parameters to the `POST`. */
fun FlowContent.logoutView(parameters: Map<String, String>) {
    div("stack") {
        div("heading") {
            p("eyebrow") { +WORDMARK }
            kodicH1("Sign out?")
            p("lead") { +"This ends your Kodic session. Apps keep their own session until you sign out there." }
        }
        form(action = "/logout", method = FormMethod.post, classes = "row-actions") {
            parameters.forEach { (name, value) -> input(type = InputType.hidden, name = name) { this.value = value } }
            button(type = ButtonType.submit, classes = "button primary") { icon(Icon.LOGOUT); +"Sign out" }
            a(href = "/account", classes = "button ghost") { +"Stay signed in" }
        }
    }
}
