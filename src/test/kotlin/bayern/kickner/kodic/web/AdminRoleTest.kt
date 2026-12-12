package bayern.kickner.kodic.web

import bayern.kickner.kodic.TestClock
import bayern.kickner.kodic.audit.AuditAction
import bayern.kickner.kodic.createTestUser
import bayern.kickner.kodic.fakeRegistration
import bayern.kickner.kodic.testServices
import bayern.kickner.kodic.user.User
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.parameters
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AdminRoleTest {

    private val clock = TestClock()
    private val services = testServices(clock, clients = emptyList())
    private val origin = services.config.origin
    private val root = services.users.createTestUser("root", isAdmin = true).also { services.passkeys.add(it.id, fakeRegistration(), "Laptop") }
    private val mia = services.users.createTestUser("mia").also { services.passkeys.add(it.id, fakeRegistration(), "Phone") }

    private fun ApplicationTestBuilder.http(): HttpClient {
        application { kodic(services) }
        return createClient { followRedirects = false }
    }

    private suspend fun HttpClient.setRole(target: User, role: String, actor: User = root, confirmed: Boolean = true): HttpResponse {
        val token = services.sessions.create(actor.id)
        val proof = if (confirmed) services.confirmations.issue(services.sessions.resolve(token)!!.id) else ""
        return submitForm("/admin/users/${target.id}/role", parameters { append("role", role); append("confirmation", proof) }) {
            header(HttpHeaders.Cookie, "$SESSION_COOKIE=$token")
            header(HttpHeaders.Origin, origin)
        }
    }

    private fun isAdmin(user: User) = services.users.findById(user.id)!!.isAdmin

    @Test
    fun `making someone an admin needs a fresh passkey confirmation`(): Unit = testApplication {
        val client = http()
        val refused = client.setRole(mia, "admin", confirmed = false)
        assertEquals(HttpStatusCode.BadRequest, refused.status)
        assertContains(refused.bodyAsText(), "Confirm the change with your passkey")
        assertFalse(isAdmin(mia))

        val response = client.setRole(mia, "admin")
        assertEquals(HttpStatusCode.Found, response.status)
        assertEquals("/admin/users/${mia.id}?notice=admin-granted", response.headers[HttpHeaders.Location])
        assertTrue(isAdmin(mia))
        assertEquals(AuditAction.ADMIN_GRANTED, services.audit.query().entries.first().action)
    }

    @Test
    fun `a new admin is equal and can take the role from the first one`(): Unit = testApplication {
        val client = http()
        client.setRole(mia, "admin")
        assertEquals(HttpStatusCode.Found, client.setRole(root, "user", actor = mia).status)
        assertFalse(isAdmin(root))
        assertEquals(AuditAction.ADMIN_REVOKED, services.audit.query().entries.first().action)

        val token = services.sessions.create(root.id)
        val page = client.get("/admin") { header(HttpHeaders.Cookie, "$SESSION_COOKIE=$token") }
        assertEquals(HttpStatusCode.Forbidden, page.status, "the role is gone at once, also for open sessions")
    }

    @Test
    fun `nobody changes his own role and only admins change roles`(): Unit = testApplication {
        val client = http()
        val self = client.setRole(root, "user")
        assertEquals(HttpStatusCode.BadRequest, self.status)
        assertContains(self.bodyAsText(), "You cannot change your own role")
        assertTrue(isAdmin(root))

        assertEquals(HttpStatusCode.Forbidden, client.setRole(mia, "admin", actor = mia).status)
        assertFalse(isAdmin(mia))
    }

    @Test
    fun `the user page offers the switch, but not on your own page`(): Unit = testApplication {
        val client = http()
        val token = services.sessions.create(root.id)
        val other = client.get("/admin/users/${mia.id}") { header(HttpHeaders.Cookie, "$SESSION_COOKIE=$token") }.bodyAsText()
        assertContains(other, "/admin/users/${mia.id}/role")
        assertContains(other, "Make admin")
        val own = client.get("/admin/users/${root.id}") { header(HttpHeaders.Cookie, "$SESSION_COOKIE=$token") }.bodyAsText()
        assertFalse(own.contains("/role\""))
        assertContains(own, "change your own role")
    }
}
