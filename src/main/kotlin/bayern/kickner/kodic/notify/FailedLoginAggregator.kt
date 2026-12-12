package bayern.kickner.kodic.notify

import bayern.kickner.kodic.audit.AuditAction
import bayern.kickner.kodic.audit.AuditLog
import kotlin.time.Duration

/**
 * Collects failed logins and reports them at most once per [window], so an attack neither floods the inbox nor the
 * audit log. [flush] is called regularly by the cleanup job.
 */
class FailedLoginAggregator(
    private val notifier: WebhookNotifier,
    private val audit: AuditLog,
    private val window: Duration,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private var count = 0
    private var windowStart = 0L
    private val addresses = linkedSetOf<String>()

    /** Counts one failed login from [address]. */
    @Synchronized
    fun record(address: String) {
        if (count == 0) windowStart = clock()
        count++
        // Bounded, so a distributed attack cannot grow the set without limit
        if (addresses.size < 20) addresses += address
    }

    /** Reports the collected failures when the window is over. */
    @Synchronized
    fun flush() {
        val windowOver = count > 0 && clock() - windowStart >= window.inWholeMilliseconds
        if (windowOver.not()) return
        audit.record(AuditAction.LOGIN_FAILED, ip = addresses.first(), detail = "$count attempt(s) in $window from ${addresses.joinToString()}")
        notifier.send(KodicEvent.FailedLogins(count, addresses.toSet(), window))
        count = 0
        addresses.clear()
    }
}
