package bayern.kickner.kodic.maintenance

import bayern.kickner.kodic.TestClock
import bayern.kickner.kodic.confidentialClient
import bayern.kickner.kodic.createTestUser
import bayern.kickner.kodic.oidc.CodeRedemption
import bayern.kickner.kodic.oidc.CodeRepository
import bayern.kickner.kodic.testServices
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.minutes

class CleanupJobTest {

    private val clock = TestClock()
    private val services = testServices(clock)
    private val codes = CodeRepository(services.db, clock = clock.function)
    private val user = services.users.createTestUser()
    private val cleanup = CleanupJob(services.db, services.failedLogins, services.audit, clock = clock.function)

    private fun issue() = codes.issue(confidentialClient.id, user.id, confidentialClient.redirectUris.single(), setOf("openid"), null, null, clock.now)

    @Test
    fun `a used code is kept as long as its tokens, an unused one goes at expiry`() {
        val used = issue()
        val unused = issue()
        assertIs<CodeRedemption.Valid>(codes.redeem(used))

        clock.advance(2.minutes)
        cleanup.runOnce()
        assertIs<CodeRedemption.Replayed>(codes.redeem(used), "a late replay is still recognised")
        assertIs<CodeRedemption.Invalid>(codes.redeem(unused))

        clock.advance(60.minutes)
        cleanup.runOnce()
        assertIs<CodeRedemption.Invalid>(codes.redeem(used))
    }
}
