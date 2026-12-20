package bayern.kickner.kodic.web

import bayern.kickner.kodic.ResultOf2
import bayern.kickner.kodic.audit.AuditAction
import bayern.kickner.kodic.notify.KodicEvent
import bayern.kickner.kodic.oidc.Client
import bayern.kickner.kodic.oidc.ClientSettings
import bayern.kickner.kodic.user.User

/**
 * What the admin entered on the app form, kept as typed so a failed attempt shows the form again unchanged.
 *
 * @property confidential The app has its own server and gets a secret. Fixed after creation.
 * @property restricted Only members of [groups] may sign in.
 * @property groups Chosen from the known groups.
 * @property alwaysPasskey Every sign-in to the app asks for the passkey.
 */
data class AppForm(
    val name: String = "",
    val confidential: Boolean = true,
    val redirectUris: String = "",
    val postLogoutRedirectUris: String = "",
    val restricted: Boolean = false,
    val groups: Set<String> = emptySet(),
    val pkce: Boolean = true,
    val alwaysPasskey: Boolean = false
) {
    /** The settings for the repository. */
    fun toSettings() = ClientSettings(
        name = name,
        redirectUris = redirectUris.lines(),
        postLogoutRedirectUris = postLogoutRedirectUris.lines(),
        allowedGroups = if (restricted) groups else emptySet(),
        pkce = pkce || confidential.not(),
        alwaysPasskey = alwaysPasskey
    )

    /** Constructors. */
    companion object {
        /** The form filled with the current settings of [client]. */
        fun of(client: Client) = AppForm(
            name = client.name,
            confidential = client.isPublic.not(),
            redirectUris = client.redirectUris.joinToString("\n"),
            postLogoutRedirectUris = client.postLogoutRedirectUris.joinToString("\n"),
            restricted = client.allowedGroups.isNotEmpty(),
            groups = client.allowedGroups.toSet(),
            pkce = client.pkce,
            alwaysPasskey = client.alwaysPasskey
        )
    }
}

/**
 * Actions on apps. Each needs [confirmed]: the route redeemed a fresh passkey confirmation of this session for it.
 */
sealed interface AppIntent {
    val confirmed: Boolean

    /** Add an app from [form]. */
    data class Create(val form: AppForm, override val confirmed: Boolean) : AppIntent

    /** Replace the settings of [clientId]. */
    data class Update(val clientId: String, val form: AppForm, override val confirmed: Boolean) : AppIntent

    /** Give [clientId] a new secret, the old one stops working. */
    data class RenewSecret(val clientId: String, override val confirmed: Boolean) : AppIntent

    /** Delete [clientId]. */
    data class Delete(val clientId: String, override val confirmed: Boolean) : AppIntent
}

/** What a handled [AppIntent] asks the route to do. */
sealed interface AppOutcome {
    /** Go to [path] (Post/Redirect/Get). */
    data class Redirect(val path: String) : AppOutcome

    /** Show the connection values with the secret in clear text, once. */
    data class ShowSecret(val client: Client, val secret: String?, val renewed: Boolean) : AppOutcome

    /** Show the form again with [message]. [clientId] `null` is the form for a new app. */
    data class Failed(val message: String, val clientId: String?, val form: AppForm?) : AppOutcome
}

/** Handles [AppIntent]s. The routes make sure only admins get here. */
class AppController(private val services: Services) {
    private val audit get() = services.audit

    /** Runs [intent] for the admin [actor], who acts from [ip]. */
    fun handle(intent: AppIntent, actor: User, ip: String): AppOutcome {
        if (intent.confirmed.not()) return AppOutcome.Failed("Confirm the change with your passkey.", intent.clientId(), intent.form())
        return when (intent) {
            is AppIntent.Create -> {
                groupProblem(intent.form)?.let { return AppOutcome.Failed(it, null, intent.form) }
                when (val result = services.clients.create(intent.form.toSettings(), intent.form.confidential)) {
                    is ResultOf2.Success -> {
                        val client = result.value.client
                        audit.record(AuditAction.APP_CREATED, actor = actor.username, app = client.name, ip = ip, detail = settingsDetail(client))
                        services.notifier.send(KodicEvent.AppCreated(client.name, actor.username, client.redirectUris))
                        AppOutcome.ShowSecret(client, result.value.secret, renewed = false)
                    }

                    is ResultOf2.Failure -> AppOutcome.Failed(result.value.message, null, intent.form)
                }
            }

            is AppIntent.Update -> {
                groupProblem(intent.form)?.let { return AppOutcome.Failed(it, intent.clientId, intent.form) }
                when (val result = services.clients.update(intent.clientId, intent.form.toSettings())) {
                    is ResultOf2.Success -> {
                        val client = result.value
                        audit.record(AuditAction.APP_UPDATED, actor = actor.username, app = client.name, ip = ip, detail = settingsDetail(client))
                        services.notifier.send(KodicEvent.AppChanged(client.name, actor.username, client.redirectUris))
                        AppOutcome.Redirect("/admin/apps/${client.id}?notice=app-updated")
                    }

                    is ResultOf2.Failure -> AppOutcome.Failed(result.value.message, intent.clientId, intent.form)
                }
            }

            is AppIntent.RenewSecret -> when (val result = services.clients.renewSecret(intent.clientId)) {
                is ResultOf2.Success -> {
                    val client = result.value.client
                    audit.record(AuditAction.APP_SECRET_RENEWED, actor = actor.username, app = client.name, ip = ip)
                    services.notifier.send(KodicEvent.AppSecretRenewed(client.name, actor.username))
                    AppOutcome.ShowSecret(client, result.value.secret, renewed = true)
                }

                is ResultOf2.Failure -> AppOutcome.Failed(result.value.message, intent.clientId, null)
            }

            is AppIntent.Delete -> when (val result = services.clients.delete(intent.clientId)) {
                is ResultOf2.Success -> {
                    audit.record(AuditAction.APP_DELETED, actor = actor.username, app = result.value.name, ip = ip)
                    services.notifier.send(KodicEvent.AppDeleted(result.value.name, actor.username))
                    AppOutcome.Redirect("/admin/apps?notice=app-deleted")
                }

                is ResultOf2.Failure -> AppOutcome.Failed(result.value.message, intent.clientId, null)
            }
        }
    }

    /** A restriction to groups needs at least one group, otherwise nobody could sign in. */
    private fun groupProblem(form: AppForm): String? =
        if (form.restricted && form.groups.isEmpty()) "Choose at least one group, or let everyone sign in." else null

    private fun AppIntent.clientId(): String? = when (this) {
        is AppIntent.Create -> null
        is AppIntent.Update -> clientId
        is AppIntent.RenewSecret -> clientId
        is AppIntent.Delete -> clientId
    }

    private fun AppIntent.form(): AppForm? = when (this) {
        is AppIntent.Create -> form
        is AppIntent.Update -> form
        else -> null
    }

    private fun settingsDetail(client: Client) = listOfNotNull(
        if (client.isPublic) "public" else "confidential",
        "groups ${client.allowedGroups.joinToString(",").ifEmpty { "everyone" }}",
        "pkce ${if (client.pkce) "required" else "optional"}",
        if (client.alwaysPasskey) "always passkey" else null,
        "redirect ${client.redirectUris.joinToString(" ")}"
    ).joinToString(", ")
}
