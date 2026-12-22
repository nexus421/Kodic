package bayern.kickner.kodic.db

import bayern.kickner.kodic.createTestUser
import bayern.kickner.kodic.tempDir
import bayern.kickner.kodic.user.Profile
import bayern.kickner.kodic.user.UserRepository
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.sql.DriverManager
import java.sql.SQLException
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

/**
 * A transaction that reads before it writes, next to another writer. SQLite refuses its write at once, so only
 * repeating the whole transaction after a pause helps, see [openDatabase].
 */
class BusyDatabaseTest {
    private val file = tempDir().resolve("kodic.db")
    private val db = openDatabase(file)
    private val users = UserRepository(db)
    private val user = users.createTestUser("alice")

    private fun nameNow() = assertNotNull(users.findById(user.id)).displayName

    /** Runs [block] while another connection holds the write lock, for [millis] or until [block] is done. */
    private fun whileLocked(millis: Long?, block: () -> Unit) {
        val locked = CountDownLatch(1)
        val done = CountDownLatch(1)
        val other = thread {
            DriverManager.getConnection("jdbc:sqlite:$file").use { connection ->
                connection.createStatement().use { it.execute("BEGIN IMMEDIATE") }
                locked.countDown()
                if (millis != null) Thread.sleep(millis) else done.await()
            }
        }
        locked.await()
        try { block() } finally { done.countDown(); other.join() }
    }

    @Test
    fun `a change waits for a short write of somebody else`() {
        whileLocked(millis = 60) { users.update(user.id, Profile("New name")) }
        assertEquals("New name", nameNow())
    }

    @Test
    fun `a change gives up when the other write does not end and leaves everything as it was`() {
        val before = nameNow()
        whileLocked(millis = null) { assertFailsWith<SQLException> { users.update(user.id, Profile("New name")) } }
        assertEquals(before, nameNow())
        users.update(user.id, Profile("New name"))
        assertEquals("New name", nameNow())
    }

    @Test
    fun `a repeated transaction leaves nothing behind from the failed tries`() {
        var tries = 0
        transaction(db) {
            tries++
            users.createTestUser("try$tries")
            if (tries < 3) throw SQLException("busy", null, 5)
        }
        assertEquals(3, tries)
        assertEquals(listOf("alice", "try3"), users.list().map { it.username }.sorted())
    }
}
