package bayern.kickner.kodic.web

import bayern.kickner.kodic.BuildConfig
import bayern.kickner.kodic.createTestUser
import bayern.kickner.kodic.notify.timestampFormat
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
import kotlin.test.assertFalse

/** The version is at the bottom of every signed-in page and nowhere before the sign-in. */
class VersionFooterTest {

    @Test
    fun `signed-in pages show version and build time in the zone of the browser`(): Unit = testApplication {
        val services = testServices()
        val root = services.users.createTestUser("root", isAdmin = true)
        application { kodic(services) }
        val token = services.sessions.create(root.id)
        val built = Instant.ofEpochMilli(BuildConfig.BUILD_TIME).atZone(ZoneId.of("Asia/Kathmandu")).format(timestampFormat)
        listOf("/account", "/admin", "/admin/users/${root.id}", "/admin/apps", "/admin/apps/new", "/admin/activity").forEach { path ->
            val page = client.get(path) { header(HttpHeaders.Cookie, "$SESSION_COOKIE=$token; $TIME_ZONE_COOKIE=Asia/Kathmandu") }.bodyAsText()
            assertContains(page, "Kodic ${BuildConfig.VERSION} (built $built)", message = path)
        }
    }

    @Test
    fun `pages before the sign-in do not show the version`(): Unit = testApplication {
        val services = testServices()
        application { kodic(services) }
        listOf("/login", "/account", "/invite/unknown", "/authorize?client_id=unknown", "/logout", "/nope").forEach { path ->
            assertFalse(BuildConfig.VERSION in client.get(path).bodyAsText(), path)
        }
    }
}
