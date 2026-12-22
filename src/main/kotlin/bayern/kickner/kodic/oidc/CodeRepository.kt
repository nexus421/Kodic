package bayern.kickner.kodic.oidc

import bayern.kickner.kodic.db.AuthCodes
import bayern.kickner.kodic.security.newToken
import bayern.kickner.kodic.security.sha256Hex
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import java.security.SecureRandom
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Lifetime of an authorization code. RFC 6749 recommends at most 10 minutes, apps exchange it within a second. */
val CODE_LIFETIME = 60.seconds

/** An authorization code as stored, without the code itself. */
data class StoredCode(
    val id: String,
    val clientId: String,
    val userId: String,
    val redirectUri: String,
    val scopes: Set<String>,
    val nonce: String?,
    val codeChallenge: String?,
    val authTime: Long
)

/** Outcome of redeeming a code. */
sealed interface CodeRedemption {
    /** First and valid use. */
    data class Valid(val code: StoredCode) : CodeRedemption

    /** The code was used before. Tokens issued with it must be revoked (RFC 6749 section 4.1.2). */
    data class Replayed(val codeId: String, val userId: String) : CodeRedemption

    /** Unknown or expired. */
    data object Invalid : CodeRedemption
}

/** Authorization codes, stored as hashes, valid once for [lifetime]. */
class CodeRepository(
    private val db: Database,
    private val lifetime: Duration = CODE_LIFETIME,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom()
) {

    /** Stores a new code and returns it in plain text, exactly once. */
    fun issue(
        clientId: String,
        userId: String,
        redirectUri: String,
        scopes: Set<String>,
        nonce: String?,
        codeChallenge: String?,
        authTime: Long
    ): String {
        val code = newToken(random)
        val now = clock()
        transaction(db) {
            AuthCodes.insert {
                it[AuthCodes.id] = UUID.randomUUID().toString()
                it[AuthCodes.codeHash] = sha256Hex(code)
                it[AuthCodes.clientId] = clientId
                it[AuthCodes.userId] = userId
                it[AuthCodes.redirectUri] = redirectUri
                it[AuthCodes.scopes] = scopes.joinToString(" ")
                it[AuthCodes.nonce] = nonce
                it[AuthCodes.codeChallenge] = codeChallenge
                it[AuthCodes.authTime] = authTime
                it[AuthCodes.expiresAt] = now + lifetime.inWholeMilliseconds
            }
        }
        return code
    }

    /**
     * Marks [code] used. Only one caller can ever get [CodeRedemption.Valid] for the same code.
     *
     * The update comes first on purpose: SQLite lets a transaction that starts with a write wait for another writer.
     * One that has read before fails at once with SQLITE_BUSY, two sign-ins at the same moment ended in a 500 that way.
     */
    fun redeem(code: String): CodeRedemption = transaction(db) {
        val hash = sha256Hex(code)
        val now = clock()
        val claimed = AuthCodes.update({ (AuthCodes.codeHash eq hash) and AuthCodes.usedAt.isNull() and (AuthCodes.expiresAt greater now) }) {
            it[AuthCodes.usedAt] = now
        } == 1
        val row = AuthCodes.selectAll().where { AuthCodes.codeHash eq hash }.singleOrNull() ?: return@transaction CodeRedemption.Invalid
        if (claimed.not()) {
            return@transaction if (row[AuthCodes.usedAt] != null) CodeRedemption.Replayed(row[AuthCodes.id], row[AuthCodes.userId]) else CodeRedemption.Invalid
        }

        CodeRedemption.Valid(
            StoredCode(
                id = row[AuthCodes.id],
                clientId = row[AuthCodes.clientId],
                userId = row[AuthCodes.userId],
                redirectUri = row[AuthCodes.redirectUri],
                scopes = row[AuthCodes.scopes].split(" ").filter { it.isNotEmpty() }.toSet(),
                nonce = row[AuthCodes.nonce],
                codeChallenge = row[AuthCodes.codeChallenge],
                authTime = row[AuthCodes.authTime]
            )
        )
    }
}
