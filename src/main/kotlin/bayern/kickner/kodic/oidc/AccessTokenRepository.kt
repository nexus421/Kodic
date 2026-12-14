package bayern.kickner.kodic.oidc

import bayern.kickner.kodic.db.AccessTokens
import bayern.kickner.kodic.db.Users
import bayern.kickner.kodic.security.newToken
import bayern.kickner.kodic.security.sha256Hex
import bayern.kickner.kodic.user.User
import bayern.kickner.kodic.user.toUser
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import java.security.SecureRandom
import java.util.UUID
import kotlin.time.Duration

/** A valid access token with its user. */
data class ResolvedAccessToken(val user: User, val clientId: String, val scopes: Set<String>)

/**
 * Opaque access tokens. Apps only use them for `/userinfo`, so a database lookup is cheap enough and every token
 * can be stopped at once: rejected while the user is disabled, deleted with the user, revoked when its code is
 * replayed.
 */
class AccessTokenRepository(
    private val db: Database,
    val lifetime: Duration,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom()
) {

    /** Issues a token and returns it in plain text, exactly once. [codeId] links it to its authorization code. */
    fun issue(userId: String, clientId: String, scopes: Set<String>, codeId: String?): String {
        val token = newToken(random)
        transaction(db) {
            AccessTokens.insert {
                it[AccessTokens.id] = UUID.randomUUID().toString()
                it[AccessTokens.tokenHash] = sha256Hex(token)
                it[AccessTokens.clientId] = clientId
                it[AccessTokens.userId] = userId
                it[AccessTokens.scopes] = scopes.joinToString(" ")
                it[AccessTokens.codeId] = codeId
                it[AccessTokens.expiresAt] = clock() + lifetime.inWholeMilliseconds
                it[AccessTokens.revoked] = false
            }
        }
        return token
    }

    /** The token's user and scopes, `null` when unknown, expired, revoked or the user is disabled. */
    fun resolve(token: String): ResolvedAccessToken? = transaction(db) {
        (AccessTokens innerJoin Users).selectAll()
            .where { (AccessTokens.tokenHash eq sha256Hex(token)) and (AccessTokens.revoked eq false) and (AccessTokens.expiresAt greater clock()) }
            .singleOrNull()
            ?.let { row ->
                ResolvedAccessToken(row.toUser(), row[AccessTokens.clientId], row[AccessTokens.scopes].split(" ").filter { it.isNotEmpty() }.toSet())
            }
            ?.takeIf { it.user.disabled.not() }
    }

    /** Revokes every token issued with the authorization code [codeId]. */
    fun revokeByCode(codeId: String): Int = transaction(db) {
        AccessTokens.update({ AccessTokens.codeId eq codeId }) { it[AccessTokens.revoked] = true }
    }
}
