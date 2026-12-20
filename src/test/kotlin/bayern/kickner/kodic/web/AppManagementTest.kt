package bayern.kickner.kodic.web

import bayern.kickner.kodic.TestClock
import bayern.kickner.kodic.audit.AuditAction
import bayern.kickner.kodic.createTestUser
import bayern.kickner.kodic.fakeRegistration
import bayern.kickner.kodic.session.CONFIRMATION_TTL
import bayern.kickner.kodic.testServices
import bayern.kickner.kodic.user.User
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.parameters
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppManagementTest {

    private val clock = TestClock()
    private val services = testServices(clock, clients = emptyList())
    private val origin = services.config.origin
    private val admin = services.users.createTestUser("root", isAdmin = true).also { services.passkeys.add(it.id, fakeRegistration(), "Laptop") }
    private val alice = services.users.createTestUser("alice", groups = setOf("family")).also { services.passkeys.add(it.id, fakeRegistration(), "Phone") }
    private val dirl = arrayOf("name" to "Dirl", "runs" to "server", "redirectUris" to "https://dirl.example.com/auth/callback\n", "access" to "everyone")

    private fun ApplicationTestBuilder.http(): HttpClient {
        application { kodic(services) }
        return createClient { followRedirects = false }
    }

    /** A session of [user] and, with [confirmed], a fresh passkey confirmation of exactly this session. */
    private fun session(user: User, confirmed: Boolean): Pair<String, String> {
        val token = services.sessions.create(user.id)
        val proof = if (confirmed) services.confirmations.issue(services.sessions.resolve(token)!!.id) else ""
        return token to proof
    }

    private suspend fun HttpClient.post(path: String, user: User, vararg fields: Pair<String, String>, confirmed: Boolean = true, proof: String? = null): HttpResponse {
        val (token, fresh) = session(user, confirmed)
        return submitForm(path, parameters {
            fields.forEach { (k, v) -> append(k, v) }
            append("confirmation", proof ?: fresh)
        }) {
            header(HttpHeaders.Cookie, "$SESSION_COOKIE=$token")
            header(HttpHeaders.Origin, origin)
        }
    }

    @Test
    fun `an app is only added with a fresh passkey confirmation`(): Unit = testApplication {
        val client = http()
        val refused = client.post("/admin/apps", admin, *dirl, confirmed = false)
        assertEquals(HttpStatusCode.BadRequest, refused.status)
        assertContains(refused.bodyAsText(), "Confirm the change with your passkey")
        assertContains(refused.bodyAsText(), "https://dirl.example.com/auth/callback")
        assertTrue(services.clients.all().isEmpty())

        val response = client.post("/admin/apps", admin, *dirl)
        val body = response.bodyAsText()
        assertEquals(HttpStatusCode.OK, response.status)
        assertContains(body, "Dirl is ready")
        assertContains(body, "shown once")
        assertContains(body, "http://localhost:8090/.well-known/openid-configuration")
        val app = assertNotNull(services.clients.find("dirl"))
        assertFalse(app.isPublic)
        assertTrue(app.pkce)
        assertFalse(body.contains(app.secretHash!!), "the page shows the secret, never its hash")
        assertEquals(AuditAction.APP_CREATED, services.audit.query().entries.first().action)
    }

    @Test
    fun `a confirmation works once, only for its own session and only for a short time`(): Unit = testApplication {
        val client = http()
        val (token, proof) = session(admin, confirmed = true)
        suspend fun send(cookie: String, value: String) = client.submitForm("/admin/apps", parameters { dirl.forEach { (k, v) -> append(k, v) }; append("confirmation", value) }) {
            header(HttpHeaders.Cookie, "$SESSION_COOKIE=$cookie")
            header(HttpHeaders.Origin, origin)
        }
        assertEquals(HttpStatusCode.BadRequest, send(services.sessions.create(admin.id), proof).status, "another session of the same admin")
        val (other, late) = session(admin, confirmed = true)
        clock.advance(CONFIRMATION_TTL)
        assertEquals(HttpStatusCode.BadRequest, send(other, late).status, "expired")
        assertTrue(services.clients.all().isEmpty())

        val (fresh, again) = session(admin, confirmed = true)
        assertEquals(HttpStatusCode.OK, send(fresh, again).status)
        assertEquals(HttpStatusCode.BadRequest, send(fresh, again).status, "used twice")
        assertEquals(1, services.clients.all().size)
        assertTrue(token.isNotEmpty())
    }

    @Test
    fun `a browser app has no secret, groups are chosen and must not be empty`(): Unit = testApplication {
        val client = http()
        val spa = arrayOf("name" to "Dirl Web", "runs" to "browser", "redirectUris" to "https://dirl.example.com/cb")
        val empty = client.post("/admin/apps", admin, *spa, "access" to "groups")
        assertEquals(HttpStatusCode.BadRequest, empty.status)
        assertContains(empty.bodyAsText(), "Choose at least one group")

        val body = client.post("/admin/apps", admin, *spa, "access" to "groups", "groups" to "family").bodyAsText()
        assertContains(body, "No secret")
        val app = services.clients.find("dirl-web")!!
        assertTrue(app.isPublic)
        assertEquals(listOf("family"), app.allowedGroups)
        assertContains(client.get("/admin/apps") { header(HttpHeaders.Cookie, "$SESSION_COOKIE=${services.sessions.create(admin.id)}") }.bodyAsText(), "family")
    }

    @Test
    fun `an app is edited, gets a new secret and is deleted`(): Unit = testApplication {
        val client = http()
        client.post("/admin/apps", admin, *dirl)
        val oldHash = services.clients.find("dirl")!!.secretHash

        val saved = client.post("/admin/apps/dirl", admin, "name" to "Dirl SSH", "redirectUris" to "https://ssh.example.com/auth/callback", "access" to "groups", "groups" to "family", "pkceOptional" to "true")
        assertEquals("/admin/apps/dirl?notice=app-updated", saved.headers[HttpHeaders.Location])
        val app = services.clients.find("dirl")!!
        assertEquals("Dirl SSH", app.name)
        assertEquals(listOf("https://ssh.example.com/auth/callback"), app.redirectUris)
        assertFalse(app.pkce)
        assertEquals(oldHash, app.secretHash)

        val renewed = client.post("/admin/apps/dirl/secret", admin)
        assertContains(renewed.bodyAsText(), "New secret for Dirl SSH")
        assertFalse(services.clients.find("dirl")!!.secretHash == oldHash)

        assertEquals("/admin/apps?notice=app-deleted", client.post("/admin/apps/dirl/delete", admin).headers[HttpHeaders.Location])
        assertNull(services.clients.find("dirl"))
        val actions = services.audit.query().entries.map { it.action }
        assertEquals(listOf(AuditAction.APP_DELETED, AuditAction.APP_SECRET_RENEWED, AuditAction.APP_UPDATED, AuditAction.APP_CREATED), actions.take(4))
    }

    @Test
    fun `an app that always asks for the passkey is saved, shown and audited`(): Unit = testApplication {
        val client = http()
        suspend fun form() = client.get("/admin/apps/dirl") { header(HttpHeaders.Cookie, "$SESSION_COOKIE=${services.sessions.create(admin.id)}") }.bodyAsText()
        val switch = "<input type=\"checkbox\" name=\"alwaysPasskey\" value=\"true\""

        client.post("/admin/apps", admin, *dirl)
        assertFalse(services.clients.find("dirl")!!.alwaysPasskey)
        assertContains(form(), "$switch>")
        assertFalse(services.audit.query().entries.first().detail!!.contains("always passkey"))

        client.post("/admin/apps/dirl", admin, *dirl, "alwaysPasskey" to "true")
        assertTrue(services.clients.find("dirl")!!.alwaysPasskey)
        assertContains(form(), "$switch checked=\"checked\">")
        assertContains(services.audit.query().entries.first().detail!!, "always passkey")

        client.post("/admin/apps", admin, "name" to "Vault", "runs" to "browser", "redirectUris" to "https://vault.example.com/cb", "access" to "everyone", "alwaysPasskey" to "true")
        assertTrue(services.clients.find("vault")!!.alwaysPasskey)
    }

    @Test
    fun `only admins manage apps, every user can confirm`(): Unit = testApplication {
        val client = http()
        assertEquals(HttpStatusCode.Forbidden, client.post("/admin/apps", alice, *dirl).status, "a confirmation gives no admin rights")
        assertTrue(services.clients.all().isEmpty())

        suspend fun start(user: User?, from: String) = client.post("/account/confirm/start") {
            if (user != null) header(HttpHeaders.Cookie, "$SESSION_COOKIE=${services.sessions.create(user.id)}")
            header(HttpHeaders.Origin, from)
            contentType(ContentType.Application.Json)
            setBody("{}")
        }
        assertEquals(HttpStatusCode.OK, start(alice, origin).status)
        assertEquals(HttpStatusCode.Unauthorized, start(null, origin).status)
        assertEquals(HttpStatusCode.Forbidden, start(admin, "https://evil.example").status)
        val ok = start(admin, origin)
        assertEquals(HttpStatusCode.OK, ok.status)
        val json = ok.bodyAsText()
        assertContains(json, "ceremonyId")
        assertContains(json, "allowCredentials")
        assertContains(json, "\"userVerification\":\"required\"")
    }

    @Test
    fun `the new app form offers only known groups`(): Unit = testApplication {
        val body = http().get("/admin/apps/new") { header(HttpHeaders.Cookie, "$SESSION_COOKIE=${services.sessions.create(admin.id)}") }.bodyAsText()
        assertContains(body, "value=\"family\"")
        assertContains(body, "data-confirm=\"passkey\"")
        assertContains(body, "dirl.example.com/auth/callback")
        assertFalse(body.contains("name=\"newGroup\""), "apps never create groups")
    }
}
