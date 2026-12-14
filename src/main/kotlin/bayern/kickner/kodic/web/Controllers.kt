package bayern.kickner.kodic.web

import bayern.kickner.kodic.ResultOf2
import bayern.kickner.kodic.audit.AuditAction
import bayern.kickner.kodic.notify.KodicEvent
import bayern.kickner.kodic.notify.formatTimestamp
import bayern.kickner.kodic.user.Profile
import bayern.kickner.kodic.user.User

// The pages follow one rule (MVI without a framework): every action is one POST, the route turns it into an intent,
// a controller's handle() does the work (checks, database, audit, webhook) and returns an outcome. The route then
// redirects, and the next GET renders the state with a view function that decides nothing.

/** What a handled intent asks the route to do. */
sealed interface Outcome {
    /** Go to [path] (Post/Redirect/Get). */
    data class Redirect(val path: String) : Outcome

    /** Show a freshly created link once. */
    data class ShowLink(
        val title: String,
        val path: String,
        val username: String,
        val expiresAt: Long,
        val details: List<Pair<String, String>>
    ) : Outcome

    /** Show [message] on the page the action came from. [userId] names the user edit page, `null` the user list. */
    data class Failed(val message: String, val userId: String? = null) : Outcome
}

/** Actions of the account page. */
sealed interface AccountIntent {
    /** Give the passkey [passkeyId] the name [label]. */
    data class Rename(val passkeyId: String, val label: String) : AccountIntent

    /** Delete the passkey [passkeyId], never the last one, and end every session but [sessionId]. */
    data class Remove(val passkeyId: String, val sessionId: String) : AccountIntent
}

/** Handles [AccountIntent]s of the signed-in user. */
class AccountController(private val services: Services) {

    /** Runs [intent] for [user], who acts from [ip]. */
    fun handle(intent: AccountIntent, user: User, ip: String): Outcome = when (intent) {
        is AccountIntent.Rename -> {
            if (services.passkeys.rename(user.id, intent.passkeyId, intent.label)) {
                services.audit.record(AuditAction.PASSKEY_RENAMED, actor = user.username, ip = ip, detail = intent.label.trim().take(64))
            }
            Outcome.Redirect("/account?notice=passkey-renamed")
        }

        is AccountIntent.Remove -> when (val result = services.passkeys.delete(user.id, intent.passkeyId)) {
            is ResultOf2.Success -> {
                // A removed passkey may be a lost device, its sessions must not outlive it
                services.sessions.revokeOthers(user.id, intent.sessionId)
                services.audit.record(AuditAction.PASSKEY_REMOVED, actor = user.username, ip = ip, detail = result.value.label)
                services.notifier.send(KodicEvent.PasskeyRemoved(user.username, result.value.label))
                Outcome.Redirect("/account?notice=passkey-removed")
            }

            is ResultOf2.Failure -> Outcome.Redirect("/account?notice=last-passkey")
        }
    }
}

/** Actions of the admin area. */
sealed interface AdminIntent {
    /** Create an invite link for a new account. An admin invite needs [confirmed], a passkey confirmation just now. */
    data class Invite(val username: String, val profile: Profile, val isAdmin: Boolean, val confirmed: Boolean) : AdminIntent

    /** Delete an open invite. */
    data class RevokeInvite(val inviteId: String) : AdminIntent

    /** Replace the profile of [userId]. */
    data class UpdateUser(val userId: String, val profile: Profile) : AdminIntent

    /** Disable [userId] and end its sessions. */
    data class Disable(val userId: String) : AdminIntent

    /** Enable [userId] again. */
    data class Enable(val userId: String) : AdminIntent

    /** Delete [userId] with everything that belongs to it. */
    data class Delete(val userId: String) : AdminIntent

    /** Create a link that adds a passkey to [userId]. For an admin account it needs [confirmed], see [Invite]. */
    data class PasskeyLink(val userId: String, val confirmed: Boolean) : AdminIntent

    /** Make [userId] an admin or a user. [confirmed] tells whether the admin confirmed it with a passkey just now. */
    data class SetAdmin(val userId: String, val isAdmin: Boolean, val confirmed: Boolean) : AdminIntent
}

/** Handles [AdminIntent]s. The routes make sure only admins get here. */
class AdminController(private val services: Services) {
    private val audit get() = services.audit

    /** Runs [intent] for the admin [actor], who acts from [ip]. */
    fun handle(intent: AdminIntent, actor: User, ip: String): Outcome = when (intent) {
        is AdminIntent.Invite -> if (intent.isAdmin && intent.confirmed.not()) Outcome.Failed("Confirm an admin invite with your passkey.") else when (val result = services.invites.createNewUserInvite(intent.username, intent.profile, intent.isAdmin)) {
            is ResultOf2.Success -> {
                audit.record(AuditAction.USER_INVITED, actor = actor.username, target = intent.username, ip = ip, detail = inviteDetail(intent))
                Outcome.ShowLink(
                    title = "Invite for ${intent.profile.displayName.trim()}",
                    path = result.value.path,
                    username = intent.username,
                    expiresAt = result.value.expiresAt,
                    details = listOf(
                        "Username" to "@${intent.username}",
                        "Email" to (intent.profile.email?.let { "$it (${if (intent.profile.emailVerified) "verified" else "unverified"})" } ?: "none"),
                        "Groups" to intent.profile.groups.sorted().joinToString(", ").ifEmpty { "none" },
                        "Role" to if (intent.isAdmin) "Administrator" else "User"
                    )
                )
            }

            is ResultOf2.Failure -> Outcome.Failed(result.value.message)
        }

        is AdminIntent.RevokeInvite -> {
            val revoked = services.invites.revoke(intent.inviteId)
            if (revoked == null) Outcome.Redirect("/admin?notice=invite-not-found") else {
                audit.record(AuditAction.INVITE_REVOKED, actor = actor.username, target = revoked.username, ip = ip)
                Outcome.Redirect("/admin?notice=invite-revoked")
            }
        }

        is AdminIntent.UpdateUser -> when (val result = services.users.update(intent.userId, intent.profile)) {
            is ResultOf2.Success -> {
                audit.record(AuditAction.USER_UPDATED, actor = actor.username, target = result.value.username, ip = ip, detail = profileDetail(result.value.profile))
                Outcome.Redirect("/admin/users/${intent.userId}?notice=user-updated")
            }

            is ResultOf2.Failure -> Outcome.Failed(result.value.message, intent.userId)
        }

        is AdminIntent.Disable -> when (val result = services.users.setDisabled(intent.userId, disabled = true, actingUserId = actor.id)) {
            is ResultOf2.Success -> {
                services.sessions.revokeAll(result.value.id)
                audit.record(AuditAction.USER_DISABLED, actor = actor.username, target = result.value.username, ip = ip)
                services.notifier.send(KodicEvent.UserDisabled(result.value.username, actor.username))
                Outcome.Redirect("/admin/users/${intent.userId}?notice=user-disabled")
            }

            is ResultOf2.Failure -> Outcome.Failed(result.value.message, intent.userId)
        }

        is AdminIntent.Enable -> when (val result = services.users.setDisabled(intent.userId, disabled = false, actingUserId = actor.id)) {
            is ResultOf2.Success -> {
                audit.record(AuditAction.USER_ENABLED, actor = actor.username, target = result.value.username, ip = ip)
                Outcome.Redirect("/admin/users/${intent.userId}?notice=user-enabled")
            }

            is ResultOf2.Failure -> Outcome.Failed(result.value.message, intent.userId)
        }

        is AdminIntent.Delete -> when (val result = services.users.delete(intent.userId, actingUserId = actor.id)) {
            is ResultOf2.Success -> {
                audit.record(AuditAction.USER_DELETED, actor = actor.username, target = result.value.username, ip = ip)
                services.notifier.send(KodicEvent.UserDeleted(result.value.username, actor.username))
                Outcome.Redirect("/admin?notice=user-deleted")
            }

            is ResultOf2.Failure -> Outcome.Failed(result.value.message, intent.userId)
        }

        is AdminIntent.SetAdmin -> if (intent.confirmed.not()) Outcome.Failed("Confirm the change with your passkey.", intent.userId) else {
            val before = services.users.findById(intent.userId)
            when (val result = services.users.setAdmin(intent.userId, intent.isAdmin, actingUserId = actor.id)) {
                is ResultOf2.Success -> {
                    val user = result.value
                    if (before != null && before.isAdmin != user.isAdmin) {
                        if (user.isAdmin) services.invites.deletePasskeyLinks(user.id)
                        audit.record(if (user.isAdmin) AuditAction.ADMIN_GRANTED else AuditAction.ADMIN_REVOKED, actor = actor.username, target = user.username, ip = ip)
                        services.notifier.send(KodicEvent.AdminRoleChanged(user.username, user.isAdmin, actor.username))
                    }
                    Outcome.Redirect("/admin/users/${intent.userId}?notice=${if (user.isAdmin) "admin-granted" else "admin-revoked"}")
                }

                is ResultOf2.Failure -> Outcome.Failed(result.value.message, intent.userId)
            }
        }

        is AdminIntent.PasskeyLink -> {
            val user = services.users.findById(intent.userId)
            if (user == null) Outcome.Failed("User not found.")
            else if (user.isAdmin && intent.confirmed.not()) Outcome.Failed("Confirm a passkey link for an admin with your passkey.", user.id)
            else {
                val invite = services.invites.createAddPasskeyInvite(user)
                audit.record(AuditAction.PASSKEY_LINK_CREATED, actor = actor.username, target = user.username, ip = ip)
                services.notifier.send(KodicEvent.AddPasskeyLinkCreated(user.username, actor.username))
                Outcome.ShowLink(
                    title = "Passkey link for ${user.displayName}",
                    path = invite.path,
                    username = user.username,
                    expiresAt = invite.expiresAt,
                    details = listOf("Account" to "@${user.username}", "Valid until" to formatTimestamp(invite.expiresAt))
                )
            }
        }
    }

    private fun inviteDetail(intent: AdminIntent.Invite) =
        listOfNotNull(if (intent.isAdmin) "admin" else null, intent.profile.groups.sorted().joinToString(",").ifEmpty { null }?.let { "groups $it" })
            .joinToString(", ").ifEmpty { null }

    private fun profileDetail(profile: Profile) =
        "groups ${profile.groups.sorted().joinToString(",").ifEmpty { "none" }}, email ${if (profile.emailVerified) "verified" else "unverified"}"
}
