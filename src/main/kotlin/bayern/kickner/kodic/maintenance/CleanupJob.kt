package bayern.kickner.kodic.maintenance

import bayern.kickner.kodic.audit.AuditLog
import bayern.kickner.kodic.db.AccessTokens
import bayern.kickner.kodic.db.AuthCodes
import bayern.kickner.kodic.db.Invites
import bayern.kickner.kodic.db.Sessions
import bayern.kickner.kodic.notify.FailedLoginAggregator
import bayern.kickner.klogger.debugLog
import bayern.kickner.klogger.warnLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import bayern.kickner.kodic.config.ACCESS_TOKEN_LIFETIME
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * Deletes expired codes, tokens, sessions and invites, removes audit files past their retention and lets
 * [failedLogins] send its report. Runs every [interval] in the scope given to [start]. A used code stays
 * [usedCodeRetention] past its expiry, as long as its access tokens live, so a late replay still revokes them.
 */
class CleanupJob(
    private val db: Database,
    private val failedLogins: FailedLoginAggregator,
    private val audit: AuditLog,
    private val interval: Duration = 1.minutes,
    private val usedCodeRetention: Duration = ACCESS_TOKEN_LIFETIME,
    private val clock: () -> Long = System::currentTimeMillis
) {

    /** Starts the loop. Cancelling [scope] stops it. */
    fun start(scope: CoroutineScope): Job = scope.launch {
        while (isActive) {
            runCatching { runOnce() }
                .onFailure { if (it is CancellationException) ensureActive() }
                .onFailure { this@CleanupJob.warnLog { "Cleanup failed: ${it.message}" } }
            delay(interval)
        }
    }

    /** One cleanup pass. Returns the number of deleted rows. */
    fun runOnce(): Int {
        failedLogins.flush()
        audit.prune()
        val now = clock()
        val deleted = transaction(db) {
            AuthCodes.deleteWhere { AuthCodes.usedAt.isNull() and (AuthCodes.expiresAt less now) } +
                AuthCodes.deleteWhere { AuthCodes.expiresAt less now - usedCodeRetention.inWholeMilliseconds } +
                AccessTokens.deleteWhere { AccessTokens.expiresAt less now } +
                Sessions.deleteWhere { Sessions.expiresAt less now } +
                Invites.deleteWhere { Invites.expiresAt less now }
        }
        if (deleted > 0) debugLog { "Cleanup removed $deleted expired row(s)" }
        return deleted
    }
}
