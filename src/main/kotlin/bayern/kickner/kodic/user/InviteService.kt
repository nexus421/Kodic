package bayern.kickner.kodic.user

import bayern.kickner.kodic.db.Invites
import bayern.kickner.kodic.passkey.PasskeyRepository
import bayern.kickner.kodic.passkey.PendingIdentity
import bayern.kickner.kodic.passkey.VerifiedRegistration
import bayern.kickner.kodic.security.newToken
import bayern.kickner.kodic.security.sha256Hex
import bayern.kickner.kodic.ResultOf2
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import java.security.SecureRandom
import java.util.UUID
import kotlin.time.Duration

private const val KIND_NEW_USER = "NEW_USER"
private const val KIND_ADD_PASSKEY = "ADD_PASSKEY"

/** What an invite does when redeemed. */
sealed interface InviteKind {
    /** Creates a new account. [isSetup] marks the first-admin link from the log. */
    data class NewUser(
        val username: String,
        val profile: Profile,
        val isAdmin: Boolean,
        val isSetup: Boolean
    ) : InviteKind

    /** Adds a passkey to an existing account, e.g. after a lost device. */
    data class AddPasskey(val user: User) : InviteKind
}

/** Username, display name and email the first admin chooses on the setup page. */
data class SetupProfile(val username: String, val displayName: String, val email: String?)

/** A stored, still valid invite. */
data class Invite(val id: String, val kind: InviteKind, val expiresAt: Long)

/** An open invite for a new account, for the admin page. */
data class OpenInvite(val id: String, val username: String, val profile: Profile, val isAdmin: Boolean, val expiresAt: Long)

/**
 * A freshly created invite. The plain [token] exists only here, the database keeps its hash.
 *
 * @property path Relative path of the invite page, `/invite/<token>`.
 */
data class IssuedInvite(val token: String, val path: String, val expiresAt: Long)

/** Expected failures when redeeming an invite. */
sealed class InviteError(val message: String) {
    data object Invalid : InviteError("This invite link is invalid, expired or already used.")
    data class User(val error: UserError) : InviteError(error.message)
}

/**
 * Invite links: the only way to get an account or a passkey without being logged in. Each link works once and
 * expires after [lifetime].
 */
class InviteService(
    private val db: Database,
    private val users: UserRepository,
    private val passkeys: PasskeyRepository,
    private val lifetime: Duration,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom()
) {

    /** Creates an invite for a new account. The username is checked now, but reserved only on redemption. */
    fun createNewUserInvite(username: String, profile: Profile, isAdmin: Boolean): ResultOf2<IssuedInvite, UserError> {
        val problem = users.checkNew(username, profile)
        if (problem != null) return ResultOf2.Failure(problem)
        val clean = profile.copy(displayName = profile.displayName.trim(), emailVerified = profile.emailVerified && profile.email != null)
        return ResultOf2.Success(insert(InviteKind.NewUser(username, clean, isAdmin, isSetup = false)))
    }

    /** Open invites for new accounts, newest first. The first-admin setup link is not listed. */
    fun openInvites(): List<OpenInvite> = transaction(db) {
        Invites.selectAll()
            .where { (Invites.kind eq KIND_NEW_USER) and (Invites.isSetup eq false) and Invites.usedAt.isNull() and (Invites.expiresAt greater clock()) }
            .mapNotNull { row ->
                val kind = row.toInvite()?.kind as? InviteKind.NewUser ?: return@mapNotNull null
                OpenInvite(row[Invites.id], kind.username, kind.profile, kind.isAdmin, row[Invites.expiresAt])
            }
            .sortedByDescending { it.expiresAt }
    }

    /** Deletes the open invite [id] and returns it. `null` when there is none. */
    fun revoke(id: String): OpenInvite? = transaction(db) {
        val invite = openInvites().firstOrNull { it.id == id } ?: return@transaction null
        Invites.deleteWhere { Invites.id eq id }
        invite
    }

    /**
     * Creates an invite that adds a passkey to [user]. Older passkey links of [user] stop working, so a new link is
     * also the way to revoke one that went to the wrong person.
     */
    fun createAddPasskeyInvite(user: User): IssuedInvite = transaction(db) {
        deletePasskeyLinks(user.id)
        insert(InviteKind.AddPasskey(user))
    }

    /**
     * Deletes the open passkey links of [userId]. Called when the user becomes an admin: a link created without step-up
     * for a normal user must not turn into a way to an admin passkey.
     */
    fun deletePasskeyLinks(userId: String): Int = transaction(db) {
        Invites.deleteWhere { (Invites.kind eq KIND_ADD_PASSKEY) and (Invites.userId eq userId) and Invites.usedAt.isNull() }
    }

    /**
     * On first start (no user at all) deletes every open setup invite and creates exactly one new one for the
     * first admin. Returns `null` when users exist.
     */
    fun createAdminSetupInviteIfNoUsers(): IssuedInvite? = transaction(db) {
        if (users.isEmpty().not()) return@transaction null
        Invites.deleteWhere { Invites.isSetup eq true }
        insert(InviteKind.NewUser("admin", Profile("Administrator"), isAdmin = true, isSetup = true))
    }

    /** The invite behind [token] when it is valid, without using it up. */
    fun peek(token: String): Invite? = transaction(db) {
        Invites.selectAll()
            .where { (Invites.tokenHash eq sha256Hex(token)) and Invites.usedAt.isNull() and (Invites.expiresAt greater clock()) }
            .singleOrNull()
            ?.toInvite()
    }

    /**
     * The account a passkey ceremony for [invite] is for. New users get their final ID now. The first-admin setup
     * takes the profile the admin typed ([setupProfile]), checked like any new user.
     */
    fun identityFor(invite: Invite, setupProfile: SetupProfile?): ResultOf2<PendingIdentity, UserError> =
        when (val kind = invite.kind) {
            is InviteKind.NewUser if kind.isSetup -> {
                val profile = setupProfile ?: SetupProfile(kind.username, kind.profile.displayName, null)
                val problem = users.checkNew(profile.username, Profile(profile.displayName, profile.email))
                if (problem != null) ResultOf2.Failure(problem)
                else ResultOf2.Success(PendingIdentity(UUID.randomUUID(), profile.username, profile.displayName.trim(), profile.email))
            }

            is InviteKind.NewUser -> ResultOf2.Success(PendingIdentity(UUID.randomUUID(), kind.username, kind.profile.displayName, kind.profile.email))
            is InviteKind.AddPasskey -> ResultOf2.Success(
                PendingIdentity(UUID.fromString(kind.user.id), kind.user.username, kind.user.displayName, kind.user.email)
            )
        }

    /**
     * Redeems [token] with a verified passkey in one transaction: marks the invite used, creates the user when
     * needed and stores the passkey. A second redemption of the same link fails.
     */
    fun redeem(
        token: String,
        identity: PendingIdentity,
        registration: VerifiedRegistration,
        label: String
    ): ResultOf2<User, InviteError> = transaction(db) {
        val invite = peek(token) ?: return@transaction ResultOf2.Failure(InviteError.Invalid)
        val now = clock()
        val claimed = Invites.update({ (Invites.id eq invite.id) and Invites.usedAt.isNull() and (Invites.expiresAt greater now) }) {
            it[Invites.usedAt] = now
        } == 1
        if (claimed.not()) return@transaction ResultOf2.Failure(InviteError.Invalid)

        val user = when (val kind = invite.kind) {
            is InviteKind.NewUser -> {
                // The setup profile was typed by the admin and checked in identityFor, other invites carry their own
                val created = if (kind.isSetup) users.create(identity.userId, identity.username, Profile(identity.displayName, identity.email), isAdmin = true)
                else users.create(identity.userId, kind.username, kind.profile, kind.isAdmin)
                when (created) {
                    is ResultOf2.Success -> created.value
                    is ResultOf2.Failure -> {
                        rollback()
                        return@transaction ResultOf2.Failure(InviteError.User(created.value))
                    }
                }
            }

            is InviteKind.AddPasskey -> users.findById(kind.user.id) ?: run {
                rollback()
                return@transaction ResultOf2.Failure(InviteError.User(UserError.NotFound))
            }
        }
        passkeys.add(user.id, registration, label)
        ResultOf2.Success(user)
    }

    private fun insert(kind: InviteKind): IssuedInvite {
        val token = newToken(random)
        val now = clock()
        val expiresAt = now + lifetime.inWholeMilliseconds
        transaction(db) {
            Invites.insert {
                it[Invites.id] = UUID.randomUUID().toString()
                it[Invites.tokenHash] = sha256Hex(token)
                it[Invites.createdAt] = now
                it[Invites.expiresAt] = expiresAt
                when (kind) {
                    is InviteKind.NewUser -> {
                        it[Invites.kind] = KIND_NEW_USER
                        it[Invites.username] = kind.username
                        it[Invites.displayName] = kind.profile.displayName
                        it[Invites.email] = kind.profile.email
                        it[Invites.emailVerified] = kind.profile.emailVerified
                        it[Invites.groups] = joinGroups(kind.profile.groups)
                        it[Invites.isAdmin] = kind.isAdmin
                        it[Invites.isSetup] = kind.isSetup
                    }

                    is InviteKind.AddPasskey -> {
                        it[Invites.kind] = KIND_ADD_PASSKEY
                        it[Invites.userId] = kind.user.id
                        it[Invites.isAdmin] = false
                        it[Invites.isSetup] = false
                    }
                }
            }
        }
        return IssuedInvite(token, "/invite/$token", expiresAt)
    }

    private fun ResultRow.toInvite(): Invite? {
        val kind = when (this[Invites.kind]) {
            KIND_NEW_USER -> InviteKind.NewUser(
                username = this[Invites.username] ?: return null,
                profile = Profile(
                    displayName = this[Invites.displayName] ?: return null,
                    email = this[Invites.email],
                    emailVerified = this[Invites.emailVerified],
                    groups = splitGroups(this[Invites.groups])
                ),
                isAdmin = this[Invites.isAdmin],
                isSetup = this[Invites.isSetup]
            )

            KIND_ADD_PASSKEY -> InviteKind.AddPasskey(this[Invites.userId]?.let { users.findById(it) } ?: return null)
            else -> return null
        }
        return Invite(this[Invites.id], kind, this[Invites.expiresAt])
    }
}
