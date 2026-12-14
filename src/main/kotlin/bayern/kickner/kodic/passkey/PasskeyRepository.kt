package bayern.kickner.kodic.passkey

import bayern.kickner.kodic.db.Passkeys
import bayern.kickner.kodic.ResultOf2
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import java.util.UUID

/** Longest passkey label. */
const val MAX_LABEL_LENGTH = 64

/** A passkey label as it is stored: trimmed, at most [MAX_LABEL_LENGTH] characters, "Passkey" when empty. */
fun cleanPasskeyLabel(label: String): String = label.trim().take(MAX_LABEL_LENGTH).ifEmpty { "Passkey" }

/** A passkey as shown on the account page. Key material stays in the repository. */
data class Passkey(
    val id: String,
    val userId: String,
    val label: String,
    val backedUp: Boolean,
    val transports: List<String>,
    val createdAt: Long,
    val lastUsedAt: Long?
)

/**
 * The verified result of a registration ceremony, not stored yet.
 *
 * @property credentialId URL-safe Base64.
 * @property publicKeyCose URL-safe Base64 of the COSE key.
 * @property transports Transport hints of the authenticator, e.g. `internal` or `hybrid`.
 */
data class VerifiedRegistration(
    val credentialId: String,
    val publicKeyCose: String,
    val signatureCount: Long,
    val backupEligible: Boolean,
    val backedUp: Boolean,
    val transports: List<String>
)

/** Reads and writes [Passkeys]. Calls inside an outer `transaction` join it. */
class PasskeyRepository(private val db: Database, private val clock: () -> Long = System::currentTimeMillis) {

    /** Stores [registration] for [userId] under [label]. */
    fun add(userId: String, registration: VerifiedRegistration, label: String): Passkey = transaction(db) {
        val passkey = Passkey(UUID.randomUUID().toString(), userId, cleanPasskeyLabel(label), registration.backedUp, registration.transports, clock(), null)
        Passkeys.insert {
            it[Passkeys.id] = passkey.id
            it[Passkeys.userId] = userId
            it[Passkeys.credentialId] = registration.credentialId
            it[Passkeys.publicKeyCose] = registration.publicKeyCose
            it[Passkeys.signatureCount] = registration.signatureCount
            it[Passkeys.label] = passkey.label
            it[Passkeys.backupEligible] = registration.backupEligible
            it[Passkeys.backedUp] = registration.backedUp
            it[Passkeys.transports] = registration.transports.joinToString(",")
            it[Passkeys.createdAt] = passkey.createdAt
        }
        passkey
    }

    /** All passkeys of [userId], oldest first. */
    fun listForUser(userId: String): List<Passkey> = transaction(db) {
        Passkeys.selectAll().where { Passkeys.userId eq userId }.map { it.toPasskey() }.sortedBy { it.createdAt }
    }

    /** Number of passkeys per user ID. */
    fun countByUser(): Map<String, Int> = transaction(db) {
        Passkeys.selectAll().groupingBy { it[Passkeys.userId] }.eachCount()
    }

    /** The latest use of any passkey per user ID. */
    fun lastUseByUser(): Map<String, Long> = transaction(db) {
        Passkeys.selectAll().mapNotNull { row -> row[Passkeys.lastUsedAt]?.let { row[Passkeys.userId] to it } }
            .groupBy({ it.first }, { it.second }).mapValues { (_, uses) -> uses.max() }
    }

    /** Renames a passkey of [userId]. False when it does not belong to that user or the label stays the same. */
    fun rename(userId: String, passkeyId: String, label: String): Boolean = transaction(db) {
        val clean = cleanPasskeyLabel(label)
        Passkeys.update({ (Passkeys.id eq passkeyId) and (Passkeys.userId eq userId) and (Passkeys.label neq clean) }) {
            it[Passkeys.label] = clean
        } == 1
    }

    /** Deletes a passkey of [userId], never the last one. */
    fun delete(userId: String, passkeyId: String): ResultOf2<Passkey, PasskeyError> = transaction(db) {
        val all = listForUser(userId)
        val target = all.firstOrNull { it.id == passkeyId } ?: return@transaction ResultOf2.Failure(PasskeyError.UnknownCredential)
        if (all.size <= 1) return@transaction ResultOf2.Failure(PasskeyError.LastPasskey)
        Passkeys.deleteWhere { (Passkeys.id eq passkeyId) and (Passkeys.userId eq userId) }
        ResultOf2.Success(target)
    }

    /** Saves the new signature counter and backup state after a successful login. */
    fun recordUse(credentialId: String, signatureCount: Long, backedUp: Boolean) {
        transaction(db) {
            Passkeys.update({ Passkeys.credentialId eq credentialId }) {
                it[Passkeys.signatureCount] = signatureCount
                it[Passkeys.backedUp] = backedUp
                it[Passkeys.lastUsedAt] = clock()
            }
        }
    }

    private fun ResultRow.toPasskey() = Passkey(
        id = this[Passkeys.id],
        userId = this[Passkeys.userId],
        label = this[Passkeys.label],
        backedUp = this[Passkeys.backedUp],
        transports = this[Passkeys.transports].split(",").filter { it.isNotEmpty() },
        createdAt = this[Passkeys.createdAt],
        lastUsedAt = this[Passkeys.lastUsedAt]
    )
}
