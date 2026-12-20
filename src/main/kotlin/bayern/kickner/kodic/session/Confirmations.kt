package bayern.kickner.kodic.session

import bayern.kickner.kodic.passkey.CeremonyStore
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** How long a fresh passkey confirmation may wait for the change it confirms. */
val CONFIRMATION_TTL: Duration = 2.minutes

/**
 * One-time proofs that the signed-in user just confirmed with a passkey (step-up). A proof belongs to one session
 * and works for exactly one change, so a stolen session cookie alone cannot add a passkey, change an app or give
 * someone the admin role. Kept in memory, a restart only means confirming again.
 */
class Confirmations(clock: () -> Long = System::currentTimeMillis) {
    private val store = CeremonyStore<String>(CONFIRMATION_TTL, maxEntries = 1_000, clock = clock)

    /** Issues a proof for the session [sessionId]. */
    fun issue(sessionId: String): String = store.put(sessionId)

    /** True when [proof] was issued for [sessionId] and is still fresh. Every proof works only once. */
    fun redeem(proof: String?, sessionId: String): Boolean {
        if (proof.isNullOrEmpty()) return false
        return store.take(proof) == sessionId
    }
}
