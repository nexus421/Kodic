package bayern.kickner.kodic.maintenance

import bayern.kickner.kodic.TestClock
import bayern.kickner.kodic.oidc.KeyChange
import bayern.kickner.kodic.tempSigningKeys
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days

class KeyRotationJobTest {

    @Test
    fun `the job reports every change`() {
        val clock = TestClock()
        val keys = tempSigningKeys(clock)
        val changes = mutableListOf<KeyChange>()
        val job = KeyRotationJob(keys, onChange = { changes += it })

        assertTrue(job.runOnce().isEmpty())
        clock.advance(89.days)
        job.runOnce()
        assertIs<KeyChange.Created>(changes.single())
        clock.advance(4.days)
        job.runOnce()
        assertIs<KeyChange.Removed>(changes.last())
        assertEquals(2, changes.size)
    }
}
