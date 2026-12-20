package bayern.kickner.kodic.web

import bayern.kickner.kodic.TestClock
import bayern.kickner.kodic.audit.AuditAction
import bayern.kickner.kodic.createTestUser
import bayern.kickner.kodic.testServices
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.server.testing.testApplication
import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Duration.Companion.hours

/** Pages show times in the zone the browser sends in [TIME_ZONE_COOKIE]. */
class LocalTimeTest {

    private val lateEvening = Instant.parse("2026-12-19T23:30:00Z").toEpochMilli()

    @Test
    fun `day and time follow the zone`() {
        val now = Instant.ofEpochMilli(lateEvening).plusSeconds(8 * 3600)
        assertEquals("Yesterday 23:30", shortTime(lateEvening, now.atZone(ZoneId.of("UTC"))))
        assertEquals("Today 00:30", shortTime(lateEvening, now.atZone(ZoneId.of("Europe/Berlin"))))
        assertEquals("1 Jul 2026 14:00", shortTime(Instant.parse("2026-07-01T12:00:00Z").toEpochMilli(), now.atZone(ZoneId.of("Europe/Berlin"))), "summer time")
    }

    @Test
    fun `a missing or invalid zone falls back to the server's`() {
        assertEquals(ZoneId.of("Europe/Berlin"), browserZone("Europe/Berlin"))
        listOf(null, "", "undefined", "Nope/City", "<script>", "x".repeat(5000)).forEach {
            assertEquals(ZoneId.systemDefault(), browserZone(it))
        }
    }

    @Test
    fun `the activity page groups by the day of the browser`(): Unit = testApplication {
        val clock = TestClock(lateEvening)
        val services = testServices(clock)
        val root = services.users.createTestUser("root", isAdmin = true)
        services.audit.record(AuditAction.USER_INVITED, actor = "root", target = "mia")
        clock.advance(8.hours)
        application { kodic(services) }
        val token = services.sessions.create(root.id)
        suspend fun activity(zone: String) = client.get("/admin/activity") {
            header(HttpHeaders.Cookie, "$SESSION_COOKIE=$token; $TIME_ZONE_COOKIE=$zone")
        }.bodyAsText()

        val berlin = activity("Europe/Berlin")
        assertContains(berlin, "Today 00:30")
        assertFalse("Yesterday" in berlin)
        val utc = activity("UTC")
        assertContains(utc, "Yesterday 23:30")
        assertFalse("Today" in utc)
    }
}
