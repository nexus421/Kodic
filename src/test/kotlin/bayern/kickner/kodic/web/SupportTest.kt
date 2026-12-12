package bayern.kickner.kodic.web

import bayern.kickner.kodic.TestClock
import bayern.kickner.kodic.passkey.CeremonyStore
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class SupportTest {

    @Test
    fun `only the authorize endpoint is a valid return target`() {
        assertEquals("/authorize?client_id=a", safeReturnPath("/authorize?client_id=a"))
        listOf(null, "https://evil.example.com", "//evil.example.com", "/admin", "/authorize?\\evil").forEach {
            assertEquals("/account", safeReturnPath(it))
        }
    }

    @Test
    fun `basic authentication is decoded twice as RFC 6749 says`() {
        val header = "Basic " + Base64.getEncoder().encodeToString("my%20app:p%40ss".toByteArray())
        assertEquals("my app" to "p@ss", parseBasicAuthorization(header))
        assertNull(parseBasicAuthorization("Bearer abc"))
        assertNull(parseBasicAuthorization("Basic !!!"))
    }

    @Test
    fun `the rate limit resets after a minute`() {
        val clock = TestClock()
        val limiter = RateLimiter(2, clock.function)
        assertTrue(limiter.tryAcquire("ip"))
        assertTrue(limiter.tryAcquire("ip"))
        assertFalse(limiter.tryAcquire("ip"))
        assertTrue(limiter.tryAcquire("other"))
        clock.advance(61.seconds)
        assertTrue(limiter.tryAcquire("ip"))
    }

    @Test
    fun `a ceremony works once and expires`() {
        val clock = TestClock()
        val store = CeremonyStore<String>(5.minutes, clock = clock.function)
        val once = store.put("a")
        assertEquals("a", store.take(once))
        assertNull(store.take(once))

        val late = store.put("b")
        clock.advance(6.minutes)
        assertNull(store.take(late))
    }

    @Test
    fun `a full ceremony store drops the oldest entry`() {
        val clock = TestClock()
        val store = CeremonyStore<String>(5.minutes, maxEntries = 2, clock = clock.function)
        val oldest = store.put("1")
        clock.advance(1.seconds)
        store.put("2")
        clock.advance(1.seconds)
        store.put("3")
        assertNull(store.take(oldest))
        assertEquals(2, store.size)
    }
}
