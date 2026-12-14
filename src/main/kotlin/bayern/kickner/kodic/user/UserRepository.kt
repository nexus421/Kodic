package bayern.kickner.kodic.user

import bayern.kickner.kodic.ResultOf2
import bayern.kickner.kodic.db.Users
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.andWhere
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import java.util.UUID

private val usernamePattern = "[a-z0-9._-]{2,32}".toRegex()

/** Group names: lowercase, short, no spaces (they are stored separated by spaces). */
private val groupPattern = "[a-z0-9._-]{1,40}".toRegex()

/** True when [name] is a valid group name. */
fun isValidGroup(name: String): Boolean = name.matches(groupPattern)

/** More groups per user make no sense for a small installation and would bloat every token. */
const val MAX_GROUPS = 20

/** Longest email the `users.email` column takes (RFC 5321 path limit). Exposed rejects longer values with an exception. */
const val MAX_EMAIL_LENGTH = 254

/** Deliberately loose: one `@`, something on both sides, a dot in the domain. The admin types it, not a stranger. */
private val emailPattern = "[^@\\s]+@[^@\\s]+\\.[^@\\s]+".toRegex()

/**
 * The part of an account an admin edits.
 *
 * @property emailVerified Whether apps may trust [email]. Set by the admin, Kodic never sends mail.
 * @property groups Group names, sent as `groups` claim and checked against a client's `allowedGroups`.
 */
data class Profile(
    val displayName: String,
    val email: String? = null,
    val emailVerified: Boolean = false,
    val groups: Set<String> = emptySet()
)

/**
 * An account.
 *
 * @property id UUID in text form, also the `sub` claim and (as 16 bytes) the WebAuthn user handle.
 * @property username Lowercase, unique, the `preferred_username` claim.
 */
data class User(
    val id: String,
    val username: String,
    val displayName: String,
    val email: String?,
    val emailVerified: Boolean,
    val groups: Set<String>,
    val isAdmin: Boolean,
    val disabled: Boolean,
    val createdAt: Long
) {
    /** The editable part. */
    val profile: Profile get() = Profile(displayName, email, emailVerified, groups)
}

/** Expected failures of user operations, each with a message for the UI. */
sealed class UserError(val message: String) {
    /** The username breaks the allowed pattern. */
    data object InvalidUsername : UserError("Usernames are 2 to 32 characters: a-z, 0-9, '.', '_' or '-'.")
    /** Another account has this username. */
    data object UsernameTaken : UserError("This username is already taken.")
    /** The display name is blank or too long. */
    data object InvalidDisplayName : UserError("The display name must be 1 to 100 characters.")
    /** The email is malformed or too long. */
    data object InvalidEmail : UserError("This does not look like an email address.")
    /** Another account has this email. */
    data object EmailTaken : UserError("Another user already has this email address.")
    /** A group name breaks the pattern, or too many groups. */
    data object InvalidGroup : UserError("Group names are 1 to 40 characters: a-z, 0-9, '.', '_' or '-', at most $MAX_GROUPS groups.")
    /** The action would leave no active admin. */
    data object LastAdmin : UserError("The last active admin cannot be disabled, demoted or deleted.")
    /** An admin tried to disable or delete his own account. */
    data object SelfAction : UserError("You cannot disable or delete your own account.")
    /** An admin tried to change his own role. */
    data object SelfRole : UserError("You cannot change your own role. Another admin can.")
    /** No user with this ID. */
    data object NotFound : UserError("User not found.")
}

/** Reads and writes [Users]. Calls inside an outer `transaction` join it. */
class UserRepository(private val db: Database, private val clock: () -> Long = System::currentTimeMillis) {

    /** Validates the input without writing, for invites that create the user later. */
    fun checkNew(username: String, profile: Profile): UserError? = transaction(db) {
        val problem = validate(username, profile)
        when {
            problem != null -> problem
            findByUsername(username) != null -> UserError.UsernameTaken
            profile.email != null && emailInUse(profile.email, exceptUserId = null) -> UserError.EmailTaken
            else -> null
        }
    }

    /** Creates a user with a fixed [id] (the passkey ceremony chose it already). */
    fun create(id: UUID, username: String, profile: Profile, isAdmin: Boolean): ResultOf2<User, UserError> =
        transaction(db) {
            val problem = checkNew(username, profile)
            if (problem != null) return@transaction ResultOf2.Failure(problem)

            val clean = profile.cleaned()
            val user = User(id.toString(), username, clean.displayName, clean.email, clean.emailVerified, clean.groups, isAdmin, false, clock())
            Users.insert {
                it[Users.id] = user.id
                it[Users.username] = user.username
                it[Users.displayName] = user.displayName
                it[Users.email] = user.email
                it[Users.emailVerified] = user.emailVerified
                it[Users.groups] = joinGroups(user.groups)
                it[Users.isAdmin] = user.isAdmin
                it[Users.disabled] = false
                it[Users.createdAt] = user.createdAt
            }
            ResultOf2.Success(user)
        }

    /** The user with [id], or `null`. */
    fun findById(id: String): User? = transaction(db) {
        Users.selectAll().where { Users.id eq id }.singleOrNull()?.toUser()
    }

    /** The user with [username], or `null`. */
    fun findByUsername(username: String): User? = transaction(db) {
        Users.selectAll().where { Users.username eq username }.singleOrNull()?.toUser()
    }

    /** All users, sorted by username. */
    fun list(): List<User> = transaction(db) {
        Users.selectAll().map { it.toUser() }.sortedBy { it.username }
    }

    /** True when there is no user at all (first start). */
    fun isEmpty(): Boolean = transaction(db) { Users.selectAll().empty() }

    /** Replaces the editable [profile] of [id]. */
    fun update(id: String, profile: Profile): ResultOf2<User, UserError> = transaction(db) {
        val existing = findById(id) ?: return@transaction ResultOf2.Failure(UserError.NotFound)
        val problem = validate(existing.username, profile)
        if (problem != null) return@transaction ResultOf2.Failure(problem)
        if (profile.email != null && emailInUse(profile.email, exceptUserId = id)) return@transaction ResultOf2.Failure(UserError.EmailTaken)

        val clean = profile.cleaned()
        Users.update({ Users.id eq id }) {
            it[Users.displayName] = clean.displayName
            it[Users.email] = clean.email
            it[Users.emailVerified] = clean.emailVerified
            it[Users.groups] = joinGroups(clean.groups)
        }
        ResultOf2.Success(existing.copy(displayName = clean.displayName, email = clean.email, emailVerified = clean.emailVerified, groups = clean.groups))
    }

    /** Disables or enables [id]. An admin cannot disable himself, and the last active admin stays. */
    fun setDisabled(id: String, disabled: Boolean, actingUserId: String): ResultOf2<User, UserError> = transaction(db) {
        val existing = findById(id) ?: return@transaction ResultOf2.Failure(UserError.NotFound)
        if (disabled && id == actingUserId) return@transaction ResultOf2.Failure(UserError.SelfAction)
        if (disabled && existing.isActiveAdmin() && countActiveAdmins() <= 1) return@transaction ResultOf2.Failure(UserError.LastAdmin)

        Users.update({ Users.id eq id }) { it[Users.disabled] = disabled }
        ResultOf2.Success(existing.copy(disabled = disabled))
    }

    /**
     * Makes [id] an admin or a user. An admin cannot change his own role, and the last active admin stays. Changing
     * to the role the user already has succeeds without a write.
     */
    fun setAdmin(id: String, isAdmin: Boolean, actingUserId: String): ResultOf2<User, UserError> = transaction(db) {
        val existing = findById(id) ?: return@transaction ResultOf2.Failure(UserError.NotFound)
        if (id == actingUserId) return@transaction ResultOf2.Failure(UserError.SelfRole)
        if (existing.isAdmin == isAdmin) return@transaction ResultOf2.Success(existing)
        if (isAdmin.not() && existing.isActiveAdmin() && countActiveAdmins() <= 1) return@transaction ResultOf2.Failure(UserError.LastAdmin)

        Users.update({ Users.id eq id }) { it[Users.isAdmin] = isAdmin }
        ResultOf2.Success(existing.copy(isAdmin = isAdmin))
    }

    /** Deletes [id] with all passkeys, sessions, codes and tokens (foreign key cascade). */
    fun delete(id: String, actingUserId: String): ResultOf2<User, UserError> = transaction(db) {
        val existing = findById(id) ?: return@transaction ResultOf2.Failure(UserError.NotFound)
        if (id == actingUserId) return@transaction ResultOf2.Failure(UserError.SelfAction)
        if (existing.isActiveAdmin() && countActiveAdmins() <= 1) return@transaction ResultOf2.Failure(UserError.LastAdmin)

        Users.deleteWhere { Users.id eq id }
        ResultOf2.Success(existing)
    }

    /** Number of admins that are not disabled. */
    fun countActiveAdmins(): Long = transaction(db) {
        Users.selectAll().where { (Users.isAdmin eq true) and (Users.disabled eq false) }.count()
    }

    private fun emailInUse(email: String, exceptUserId: String?): Boolean {
        val query = Users.selectAll().where { Users.email eq email }
        if (exceptUserId != null) query.andWhere { Users.id neq exceptUserId }
        return query.empty().not()
    }

    private fun validate(username: String, profile: Profile): UserError? {
        val validEmail = profile.email == null || (profile.email.length <= MAX_EMAIL_LENGTH && profile.email.matches(emailPattern))
        val validGroups = profile.groups.size <= MAX_GROUPS && profile.groups.all { it.matches(groupPattern) }
        return when {
            username.matches(usernamePattern).not() -> UserError.InvalidUsername
            profile.displayName.isBlank() || profile.displayName.trim().length > 100 -> UserError.InvalidDisplayName
            validEmail.not() -> UserError.InvalidEmail
            validGroups.not() -> UserError.InvalidGroup
            else -> null
        }
    }

    private fun User.isActiveAdmin() = isAdmin && disabled.not()
}

/** A profile as it is stored: trimmed display name, no mail status without a mail. */
private fun Profile.cleaned() = copy(displayName = displayName.trim(), emailVerified = emailVerified && email != null)

/** Maps a row of [Users]. */
internal fun ResultRow.toUser() = User(
    id = this[Users.id],
    username = this[Users.username],
    displayName = this[Users.displayName],
    email = this[Users.email],
    emailVerified = this[Users.emailVerified],
    groups = splitGroups(this[Users.groups]),
    isAdmin = this[Users.isAdmin],
    disabled = this[Users.disabled],
    createdAt = this[Users.createdAt]
)

/** Stores groups sorted and separated by single spaces. */
fun joinGroups(groups: Set<String>): String = groups.sorted().joinToString(" ")

/** Reads groups stored by [joinGroups]. */
fun splitGroups(value: String): Set<String> = value.split(" ").filter { it.isNotEmpty() }.toSet()

/** Turns a form value into groups: separated by spaces or commas, lowercased, duplicates removed. */
fun parseGroups(value: String?): Set<String> =
    value.orEmpty().split(' ', ',', '\n', '\t').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()

/** Turns a form value into an optional email: blank becomes `null`, everything else is trimmed and lowercased. */
fun normalizeEmail(value: String?): String? = value?.trim()?.lowercase()?.ifEmpty { null }
