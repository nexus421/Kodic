package bayern.kickner.kodic.oidc

import bayern.kickner.kodic.TEST_CHALLENGE
import bayern.kickner.kodic.TestClock
import bayern.kickner.kodic.confidentialClient
import bayern.kickner.kodic.createTestUser
import bayern.kickner.kodic.db.openDatabase
import bayern.kickner.kodic.seed
import bayern.kickner.kodic.tempDir
import bayern.kickner.kodic.user.UserRepository
import java.sql.DriverManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.seconds

/** [CodeRepository.redeem] next to other transactions, and its answer for every state of a code. */
class CodeRepositoryTest {

    private val clock = TestClock()
    private val file = tempDir().resolve("kodic.db")
    private val db = openDatabase(file)
    private val codes = CodeRepository(db, clock = clock.function)
    private val user = UserRepository(db, clock.function).createTestUser()

    init {
        ClientRepository(db, clock.function).seed(listOf(confidentialClient))
    }

    private fun issueCode() =
        codes.issue(confidentialClient.id, user.id, confidentialClient.redirectUris.single(), setOf("openid"), "n-1", TEST_CHALLENGE, clock.now)

    @Test
    fun `a code is redeemed while another transaction writes`() {
        val code = issueCode()
        val locked = CountDownLatch(1)
        // Another login that holds SQLite's write lock for a moment
        val other = thread {
            DriverManager.getConnection("jdbc:sqlite:$file").use { connection ->
                connection.createStatement().use { statement ->
                    statement.execute("BEGIN IMMEDIATE")
                    locked.countDown()
                    Thread.sleep(300)
                    statement.execute("COMMIT")
                }
            }
        }
        locked.await()
        assertIs<CodeRedemption.Valid>(codes.redeem(code))
        other.join()
    }

    @Test
    fun `only one of many simultaneous callers redeems a code`() {
        val executor = Executors.newFixedThreadPool(8)
        try {
            repeat(20) {
                val code = issueCode()
                val start = CountDownLatch(1)
                val results = List(8) { executor.submit<CodeRedemption> { start.await(); codes.redeem(code) } }
                start.countDown()
                val outcomes = results.map { it.get() }
                assertEquals(1, outcomes.count { it is CodeRedemption.Valid })
                assertEquals(7, outcomes.count { it is CodeRedemption.Replayed })
            }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `a used code counts as replayed even after it expired`() {
        val code = issueCode()
        val first = assertIs<CodeRedemption.Valid>(codes.redeem(code))
        clock.advance(61.seconds)
        assertEquals(CodeRedemption.Replayed(first.code.id, user.id), codes.redeem(code))
    }

    @Test
    fun `an unused expired code and an unknown code are invalid`() {
        val code = issueCode()
        clock.advance(61.seconds)
        assertEquals(CodeRedemption.Invalid, codes.redeem(code))
        assertEquals(CodeRedemption.Invalid, codes.redeem(code), "a refused code is not marked used")
        assertEquals(CodeRedemption.Invalid, codes.redeem("unknown"))
    }

    @Test
    fun `a redeemed code carries what it was issued with`() {
        val stored = assertIs<CodeRedemption.Valid>(codes.redeem(issueCode())).code
        assertEquals(
            StoredCode(stored.id, confidentialClient.id, user.id, confidentialClient.redirectUris.single(), setOf("openid"), "n-1", TEST_CHALLENGE, clock.now),
            stored
        )
    }
}
