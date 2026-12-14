package bayern.kickner.kodic.audit

import bayern.kickner.kodic.TestClock
import bayern.kickner.kodic.tempDir
import java.nio.file.Files
import kotlin.io.path.listDirectoryEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

class AuditLogTest {

    private val clock = TestClock()
    private val directory = tempDir().resolve("audit")
    private val log = AuditLog(directory, clock.function)

    @Test
    fun `a page far past the end is capped instead of an overflow`() {
        log.record(AuditAction.LOGIN, actor = "alice")
        val page = log.query(page = 100_000_000)
        assertEquals(0, page.page)
        assertEquals(1, page.entries.size)
        assertFalse(page.hasOlder)
    }

    @Test
    fun `a broken surrogate in a detail does not lose the entry`() {
        log.record(AuditAction.PASSKEY_ADDED, actor = "alice", detail = "Phone \ud83d")
        assertEquals("Phone ?", log.query().entries.single().detail)
    }

    @Test
    fun `entries come back newest first, filtered and paged`() {
        log.record(AuditAction.LOGIN, actor = "alice", ip = "198.51.100.4")
        clock.advance(1.minutes)
        log.record(AuditAction.APP_SIGN_IN, actor = "alice", app = "Grafana")
        clock.advance(1.minutes)
        log.record(AuditAction.USER_DISABLED, actor = "alice", target = "bob")
        clock.advance(1.minutes)
        log.record(AuditAction.LOGIN, actor = "carol")

        assertEquals(listOf(AuditAction.LOGIN, AuditAction.USER_DISABLED, AuditAction.APP_SIGN_IN, AuditAction.LOGIN), log.query().entries.map { it.action })
        assertEquals(listOf("carol"), log.query(AuditFilter(user = "carol")).entries.map { it.actor })
        assertEquals(1, log.query(AuditFilter(user = "bob")).total, "target counts as user")
        assertEquals(listOf(AuditAction.APP_SIGN_IN), log.query(AuditFilter(app = "Grafana")).entries.map { it.action })
        assertEquals(3, log.query(AuditFilter(category = AuditCategory.SIGN_IN)).total)
        assertEquals(2, log.query(AuditFilter(since = clock.now - 90_000)).total)

        val page = log.query(page = 1, pageSize = 3)
        assertEquals(1, page.entries.size)
        assertFalse(page.hasOlder)
        assertTrue(log.query(page = 0, pageSize = 3).hasOlder)
    }

    @Test
    fun `months go to their own files, broken lines are skipped and old files are pruned`() {
        log.record(AuditAction.LOGIN, actor = "old")
        clock.advance(40.days)
        log.record(AuditAction.LOGIN, actor = "new")
        assertEquals(2, directory.listDirectoryEntries().size)
        val current = directory.listDirectoryEntries().maxBy { it.fileName.toString() }
        Files.writeString(current, Files.readString(current) + "not json\n")
        assertEquals(listOf("new", "old"), log.query().entries.map { it.actor })

        clock.advance(80.days)
        assertEquals(1, log.prune(), "only the month that ended before the retention")
        assertEquals(1, directory.listDirectoryEntries().size)
        assertEquals(listOf("new"), log.query().entries.map { it.actor })
        clock.advance(20.days)
        assertTrue(log.query().entries.isEmpty(), "older than 90 days is not shown, even before pruning")
    }

    @Test
    fun `a missing directory reads as empty`() {
        assertEquals(0, AuditLog(tempDir().resolve("nothing"), clock.function).query().total)
    }
}
