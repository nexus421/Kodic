package bayern.kickner.kodic.maintenance

import bayern.kickner.kodic.oidc.KeyChange
import bayern.kickner.kodic.oidc.SigningKeys
import bayern.kickner.klogger.warnLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * Keeps the signing keys current: picks up a key file changed by `rotate-key`, creates the next key when the active
 * one is due and removes keys whose grace is over. Every change goes to [onChange] (audit log, webhook).
 */
class KeyRotationJob(
    private val keys: SigningKeys,
    private val onChange: (KeyChange) -> Unit,
    private val interval: Duration = 1.minutes
) {

    /** Starts the loop. Cancelling [scope] stops it. */
    fun start(scope: CoroutineScope): Job = scope.launch {
        while (isActive) {
            runCatching { runOnce() }
                .onFailure { if (it is CancellationException) ensureActive() }
                .onFailure { this@KeyRotationJob.warnLog { "Key rotation failed: ${it.message}" } }
            delay(interval)
        }
    }

    /** One step. Returns what changed. */
    fun runOnce(): List<KeyChange> {
        keys.reloadIfChanged()
        return keys.rotateIfDue().onEach(onChange)
    }
}
