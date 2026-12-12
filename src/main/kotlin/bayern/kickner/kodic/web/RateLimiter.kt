package bayern.kickner.kodic.web

import java.util.concurrent.ConcurrentHashMap

/** Length of one rate limit window. */
private const val WINDOW_MILLIS = 60_000L

/**
 * Fixed one-minute windows per key (client address plus endpoint). Enough to slow down guessing at login, invite
 * and token endpoints, cheap enough to sit in front of every attempt.
 */
class RateLimiter(private val limitPerMinute: Int, private val clock: () -> Long = System::currentTimeMillis) {
    private data class Window(val start: Long, val count: Int)

    private val windows = ConcurrentHashMap<String, Window>()

    /** True when [key] may make another attempt now. Counts the attempt. */
    fun tryAcquire(key: String): Boolean {
        val now = clock()
        if (windows.size > 100_000) windows.entries.removeIf { now - it.value.start >= WINDOW_MILLIS }
        val window = windows.compute(key) { _, current ->
            val expired = current == null || now - current.start >= WINDOW_MILLIS
            if (expired) Window(now, 1) else current.copy(count = current.count + 1)
        }!!
        return window.count <= limitPerMinute
    }
}
