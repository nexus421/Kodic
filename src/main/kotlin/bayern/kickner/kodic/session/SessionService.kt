package bayern.kickner.kodic.session

import bayern.kickner.kodic.db.Sessions
import bayern.kickner.kodic.db.Users
import bayern.kickner.kodic.security.newToken
import bayern.kickner.kodic.security.sha256Hex
import bayern.kickner.kodic.user.User
import bayern.kickner.kodic.user.toUser
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.security.SecureRandom
import java.util.UUID
import kotlin.time.Duration

/**
 * A valid Kodic session.
 *
 * @property authTime When the user last proved presence with a passkey, Unix milliseconds. Becomes `auth_time`.
 */
data class ActiveSession(val id: String, val user: User, val authTime: Long)

/**
 * Browser sessions at Kodic. The cookie holds a random token, the database only its hash. Lifetime is absolute,
 * there is no sliding expiry.
 */
class SessionService(
    private val db: Database,
    private val lifetime: Duration,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom()
) {

    /** Seconds until a new session expires, for the cookie's `Max-Age`. */
    val lifetimeSeconds: Long get() = lifetime.inWholeSeconds

    /**
     * Creates a session for [userId] right after a passkey login and returns the cookie value. The caller revokes
     * any session the browser had before, so a planted session ID never becomes a logged-in one.
     */
    fun create(userId: String): String {
        val token = newToken(random)
        val now = clock()
        transaction(db) {
            Sessions.insert {
                it[Sessions.id] = UUID.randomUUID().toString()
                it[Sessions.tokenHash] = sha256Hex(token)
                it[Sessions.userId] = userId
                it[Sessions.authTime] = now
                it[Sessions.expiresAt] = now + lifetime.inWholeMilliseconds
            }
        }
        return token
    }

    /** The session for [cookieValue], `null` when unknown, expired or the user is disabled. */
    fun resolve(cookieValue: String?): ActiveSession? {
        if (cookieValue.isNullOrBlank()) return null
        return transaction(db) {
            (Sessions innerJoin Users).selectAll()
                .where { (Sessions.tokenHash eq sha256Hex(cookieValue)) and (Sessions.expiresAt greater clock()) }
                .singleOrNull()
                ?.let { row -> ActiveSession(row[Sessions.id], row.toUser(), row[Sessions.authTime]) }
                ?.takeIf { it.user.disabled.not() }
        }
    }

    /** Ends the session behind [cookieValue]. Unknown values are ignored. */
    fun revoke(cookieValue: String?) {
        if (cookieValue.isNullOrBlank()) return
        transaction(db) { Sessions.deleteWhere { Sessions.tokenHash eq sha256Hex(cookieValue) } }
    }

    /** Ends every session of [userId] except [keepSessionId], e.g. after a passkey was removed. */
    fun revokeOthers(userId: String, keepSessionId: String) {
        transaction(db) { Sessions.deleteWhere { (Sessions.userId eq userId) and (Sessions.id neq keepSessionId) } }
    }

    /** Ends every session of [userId], e.g. when the account is disabled. */
    fun revokeAll(userId: String) {
        transaction(db) { Sessions.deleteWhere { Sessions.userId eq userId } }
    }
}
