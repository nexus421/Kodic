package bayern.kickner.kodic.passkey

import bayern.kickner.kodic.security.newToken
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration

/**
 * Short-lived in-memory storage for running WebAuthn ceremonies (the challenge has to survive from `start` to
 * `finish`). A restart drops every running ceremony, the user then simply tries again.
 *
 * @param ttl How long a ceremony may take.
 * @param maxEntries Upper bound against memory exhaustion by endless `start` calls. When full, expired entries
 * are dropped first, then the oldest.
 */
class CeremonyStore<T : Any>(
    private val ttl: Duration,
    private val maxEntries: Int = 10_000,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom()
) {
    private data class Entry<T>(val value: T, val expiresAt: Long)

    private val entries = ConcurrentHashMap<String, Entry<T>>()

    /** Stores [value] and returns its random ID. */
    fun put(value: T): String {
        if (entries.size >= maxEntries) evict()
        val id = newToken(random)
        entries[id] = Entry(value, clock() + ttl.inWholeMilliseconds)
        return id
    }

    /** Removes every entry whose value matches [predicate], expired or not. */
    fun removeIf(predicate: (T) -> Boolean) {
        entries.values.removeIf { predicate(it.value) }
    }

    /** Removes and returns the value for [id], `null` when unknown or expired. Each ID works only once. */
    fun take(id: String): T? {
        val entry = entries.remove(id) ?: return null
        val expired = entry.expiresAt <= clock()
        return if (expired) null else entry.value
    }

    /** Number of stored entries, expired ones included. For tests. */
    val size: Int get() = entries.size

    private fun evict() {
        val now = clock()
        entries.entries.removeIf { it.value.expiresAt <= now }
        if (entries.size < maxEntries) return
        val oldest = entries.entries.sortedBy { it.value.expiresAt }.take(entries.size - maxEntries + 1)
        oldest.forEach { entries.remove(it.key) }
    }
}
