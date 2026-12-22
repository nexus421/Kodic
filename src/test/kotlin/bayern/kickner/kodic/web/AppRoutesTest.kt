package bayern.kickner.kodic.web

import bayern.kickner.kodic.TEST_CHALLENGE
import bayern.kickner.kodic.TestClock
import bayern.kickner.kodic.audit.AuditAction
import bayern.kickner.kodic.createTestUser
import bayern.kickner.kodic.familyClient
import bayern.kickner.kodic.fakeRegistration
import bayern.kickner.kodic.legacyClient
import bayern.kickner.kodic.testClients
import bayern.kickner.kodic.testServices
import bayern.kickner.kodic.user.User
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.setBody
import io.ktor.client.request.post
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.parameters
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.net.URLEncoder
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours

class AppRoutesTest {

    private val clock = TestClock()
    private val services = testServices(clock)
    private val origin = services.config.origin
    private val admin = services.users.createTestUser("root", isAdmin = true, email = "root@example.com").also { services.passkeys.add(it.id, fakeRegistration(), "Laptop") }
    private val alice = services.users.createTestUser("alice").also { services.passkeys.add(it.id, fakeRegistration(), "Phone") }

    private fun ApplicationTestBuilder.http(): HttpClient {
        application { kodic(services) }
        return createClient { followRedirects = false }
    }

    private fun cookie(user: User) = "$SESSION_COOKIE=${services.sessions.create(user.id)}"

    private suspend fun HttpClient.post(path: String, user: User, vararg fields: Pair<String, String>, from: String = origin): HttpResponse =
        submitForm(path, parameters { fields.forEach { (k, v) -> append(k, v) } }) {
            header(HttpHeaders.Cookie, cookie(user))
            header(HttpHeaders.Origin, from)
        }

    private suspend fun HttpClient.page(path: String, user: User?): HttpResponse =
        get(path) { if (user != null) header(HttpHeaders.Cookie, cookie(user)) }

    @Test
    fun `healthz answers ok and security headers keep same-origin referrers`(): Unit = testApplication {
        val response = http().get("/healthz")
        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("ok", response.bodyAsText())
        assertEquals("same-origin", response.headers["Referrer-Policy"])
    }

    @Test
    fun `the login page names the app from the return path`(): Unit = testApplication {
        val client = http()
        val back = URLEncoder.encode("/authorize?client_id=${familyClient.id}&x=1", Charsets.UTF_8)
        val body = client.get("/login?return=$back").bodyAsText()
        assertContains(body, "Sign in to")
        assertContains(body, "Photos")
        assertContains(body, "data-webauthn=\"login\"")
        assertContains(client.get("/login").bodyAsText(), "your account")
        assertEquals(familyClient.id, clientIdOf("/authorize?client_id=${familyClient.id}"))
        assertNull(clientIdOf("/account"))
    }

    @Test
    fun `the setup invite asks for the profile`(): Unit = testApplication {
        val fresh = testServices()
        val setup = fresh.invites.createAdminSetupInviteIfNoUsers()!!
        application { kodic(fresh) }
        val body = createClient { followRedirects = false }.get(setup.path).bodyAsText()
        assertContains(body, "Set up Kodic")
        assertContains(body, "name=\"username\"")
        assertContains(body, "data-webauthn=\"register\"")
        assertEquals(HttpStatusCode.NotFound, client.get("/invite/nope").status)
    }

    @Test
    fun `the account page needs a session and warns about a single passkey`(): Unit = testApplication {
        val client = http()
        assertEquals("/login", client.page("/account", null).headers[HttpHeaders.Location])
        val body = client.page("/account", alice).bodyAsText()
        assertContains(body, "Only one passkey")
        assertContains(body, "Phone")
        assertFalse(body.contains("href=\"/admin\""), "no admin navigation for users")
    }

    @Test
    fun `the account activity hides older accounts of the same name and the admin's address`(): Unit = testApplication {
        clock.advance((-1).hours)
        services.audit.record(AuditAction.PASSKEY_ADDED, actor = "alice", ip = "198.51.100.23", detail = "Old phone")
        clock.advance(1.hours)
        services.audit.record(AuditAction.USER_UPDATED, actor = "root", target = "alice", ip = "203.0.113.50")
        services.audit.record(AuditAction.PASSKEY_ADDED, actor = "alice", ip = "192.0.2.7", detail = "Tablet")

        val body = http().page("/account", alice).bodyAsText()
        assertContains(body, "Tablet")
        assertContains(body, "192.0.2.7")
        assertContains(body, AuditAction.USER_UPDATED.text)
        assertFalse(body.contains("203.0.113.50"), "no admin address")
        assertFalse(body.contains("Old phone"), "no history from before the account")
    }

    @Test
    fun `passkeys are renamed and the last one stays`(): Unit = testApplication {
        val client = http()
        val passkey = services.passkeys.listForUser(alice.id).single()
        assertEquals("/account?notice=passkey-renamed", client.post("/account/passkeys/${passkey.id}/rename", alice, "label" to "iPhone").headers[HttpHeaders.Location])
        assertEquals("iPhone", services.passkeys.listForUser(alice.id).single().label)
        assertEquals("/account?notice=last-passkey", client.post("/account/passkeys/${passkey.id}/delete", alice).headers[HttpHeaders.Location])
        assertEquals(AuditAction.PASSKEY_RENAMED, services.audit.query().entries.first().action)
        client.post("/account/passkeys/${passkey.id}/rename", alice, "label" to " iPhone ")
        assertEquals(1, services.audit.query().entries.count { it.action == AuditAction.PASSKEY_RENAMED }, "an unchanged label is no change")
    }

    @Test
    fun `removing a passkey ends the other sessions of the account`(): Unit = testApplication {
        val client = http()
        val extra = services.passkeys.add(alice.id, fakeRegistration(), "Lost phone")
        val here = services.sessions.create(alice.id)
        val elsewhere = services.sessions.create(alice.id)
        val response = client.submitForm("/account/passkeys/${extra.id}/delete", parameters {}) {
            header(HttpHeaders.Cookie, "$SESSION_COOKIE=$here")
            header(HttpHeaders.Origin, origin)
        }
        assertEquals("/account?notice=passkey-removed", response.headers[HttpHeaders.Location])
        assertNull(services.sessions.resolve(elsewhere))
        assertEquals(alice.id, services.sessions.resolve(here)?.user?.id)
    }

    @Test
    fun `admin pages are only for admins`(): Unit = testApplication {
        val client = http()
        listOf("/admin", "/admin/apps", "/admin/apps/new", "/admin/apps/app", "/admin/activity", "/admin/users/${alice.id}").forEach {
            assertEquals(HttpStatusCode.Forbidden, client.page(it, alice).status, it)
            assertEquals(HttpStatusCode.OK, client.page(it, admin).status, it)
        }
        assertEquals(HttpStatusCode.Forbidden, client.post("/admin/users/${admin.id}/disable", alice).status)
    }

    @Test
    fun `an invite shows its link once and appears in the list`(): Unit = testApplication {
        val client = http()
        val response = client.post("/admin/invites", admin, "username" to "Tom", "displayName" to "Tom", "email" to "tom@example.com", "emailVerified" to "true", "groups" to "family", "newGroup" to "Dirl-Admins")
        val body = response.bodyAsText()
        assertEquals(HttpStatusCode.OK, response.status)
        assertContains(body, "http://localhost:8090/invite/")
        assertContains(body, "data-copy=\"link\"")
        assertContains(body, "dirl-admins, family")

        val invite = services.invites.openInvites().single()
        assertEquals(setOf("family", "dirl-admins"), invite.profile.groups)
        assertTrue(invite.profile.emailVerified)
        assertContains(client.page("/admin", admin).bodyAsText(), "Invited")
        assertEquals(AuditAction.USER_INVITED, services.audit.query().entries.first().action)

        assertEquals("/admin?notice=invite-revoked", client.post("/admin/invites/${invite.id}/revoke", admin).headers[HttpHeaders.Location])
        assertTrue(services.invites.openInvites().isEmpty())
        assertEquals("/admin?notice=invite-not-found", client.post("/admin/invites/${invite.id}/revoke", admin).headers[HttpHeaders.Location])
    }

    @Test
    fun `a bad invite shows the reason`(): Unit = testApplication {
        val response = http().post("/admin/invites", admin, "username" to "x", "displayName" to "X")
        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertContains(response.bodyAsText(), "Usernames are 2 to 32 characters")
    }

    @Test
    fun `an admin edits profile, mail status and groups`(): Unit = testApplication {
        val client = http()
        val response = client.post("/admin/users/${alice.id}", admin, "displayName" to "Alice B", "email" to "Alice@Example.com", "emailVerified" to "true", "groups" to "family")
        assertEquals("/admin/users/${alice.id}?notice=user-updated", response.headers[HttpHeaders.Location])
        val updated = services.users.findById(alice.id)!!
        assertEquals("alice@example.com", updated.email)
        assertTrue(updated.emailVerified)
        assertEquals(setOf("family"), updated.groups)

        val bad = client.post("/admin/users/${alice.id}", admin, "displayName" to "Alice", "newGroup" to "Bad!Group")
        assertEquals(HttpStatusCode.BadRequest, bad.status)
        assertContains(bad.bodyAsText(), "Group names are")
    }

    @Test
    fun `disabling ends sessions, an admin cannot disable himself`(): Unit = testApplication {
        val client = http()
        val aliceCookie = services.sessions.create(alice.id)
        client.post("/admin/users/${alice.id}/disable", admin)
        assertNull(services.sessions.resolve(aliceCookie))
        assertTrue(services.users.findById(alice.id)!!.disabled)

        val self = client.post("/admin/users/${admin.id}/disable", admin)
        assertEquals(HttpStatusCode.BadRequest, self.status)
        assertContains(self.bodyAsText(), "your own account")
        assertEquals(AuditAction.USER_DISABLED, services.audit.query().entries.first().action)
    }

    @Test
    fun `a passkey link is shown once`(): Unit = testApplication {
        val body = http().post("/admin/users/${alice.id}/passkey-link", admin).bodyAsText()
        assertContains(body, "Passkey link for Alice")
        assertContains(body, "/invite/")
        assertEquals(AuditAction.PASSKEY_LINK_CREATED, services.audit.query().entries.first().action)
    }

    @Test
    fun `whatever gives admin rights or an admin passkey needs a passkey confirmation`(): Unit = testApplication {
        val client = http()
        val session = services.sessions.create(admin.id)
        val sessionId = services.sessions.resolve(session)!!.id
        suspend fun post(path: String, vararg fields: Pair<String, String>) =
            client.submitForm(path, parameters { fields.forEach { (k, v) -> append(k, v) } }) {
                header(HttpHeaders.Cookie, "$SESSION_COOKIE=$session")
                header(HttpHeaders.Origin, origin)
            }
        suspend fun startPasskey(body: String) = client.post("/account/passkeys/start") {
            header(HttpHeaders.Cookie, "$SESSION_COOKIE=$session")
            header(HttpHeaders.Origin, origin)
            header(HttpHeaders.ContentType, "application/json")
            setBody(body)
        }

        assertContains(post("/admin/invites", "username" to "eve", "displayName" to "Eve", "isAdmin" to "true").bodyAsText(), "Confirm an admin invite")
        assertTrue(services.invites.openInvites().isEmpty())
        assertContains(post("/admin/invites", "username" to "eve", "displayName" to "Eve", "isAdmin" to "true", "confirmation" to services.confirmations.issue(sessionId)).bodyAsText(), "/invite/")

        assertContains(post("/admin/users/${admin.id}/passkey-link").bodyAsText(), "Confirm a passkey link for an admin")
        assertContains(post("/admin/users/${admin.id}/passkey-link", "confirmation" to services.confirmations.issue(sessionId)).bodyAsText(), "/invite/")

        assertEquals(HttpStatusCode.Forbidden, startPasskey("{}").status)
        assertEquals(HttpStatusCode.OK, startPasskey("""{"confirmation":"${services.confirmations.issue(sessionId)}"}""").status)
    }

    @Test
    fun `every user confirms with a passkey before adding one, each confirmation works once and in its own session`(): Unit = testApplication {
        val client = http()
        val session = services.sessions.create(alice.id)
        val proof = services.confirmations.issue(services.sessions.resolve(session)!!.id)
        val foreign = services.confirmations.issue(services.sessions.resolve(services.sessions.create(alice.id))!!.id)
        suspend fun start(body: String) = client.postJson(services, "/account/passkeys/start", session, body).status

        assertEquals(HttpStatusCode.Forbidden, start("{}"))
        assertEquals(HttpStatusCode.Forbidden, start(""))
        assertEquals(HttpStatusCode.Forbidden, start("""{"confirmation":"$foreign"}"""), "another session of the same user")
        assertEquals(HttpStatusCode.OK, start("""{"confirmation":"$proof"}"""))
        assertEquals(HttpStatusCode.Forbidden, start("""{"confirmation":"$proof"}"""), "used twice")
        assertContains(client.page("/account", alice).bodyAsText(), "data-confirm=\"passkey\"")
    }

    @Test
    fun `making a user an admin ends the passkey links created for the user before`(): Unit = testApplication {
        val client = http()
        val session = services.sessions.create(admin.id)
        val sessionId = services.sessions.resolve(session)!!.id
        val link = services.invites.createAddPasskeyInvite(alice)
        val promoted = client.submitForm("/admin/users/${alice.id}/role", parameters {
            append("role", "admin"); append("confirmation", services.confirmations.issue(sessionId))
        }) {
            header(HttpHeaders.Cookie, "$SESSION_COOKIE=$session")
            header(HttpHeaders.Origin, origin)
        }
        assertEquals("/admin/users/${alice.id}?notice=admin-granted", promoted.headers[HttpHeaders.Location])
        assertNull(services.invites.peek(link.token), "a link from before the promotion would give an admin passkey without step-up")
    }

    @Test
    fun `form posts from another origin are rejected`(): Unit = testApplication {
        val response = http().post("/admin/users/${alice.id}/disable", admin, from = "https://evil.example")
        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertFalse(services.users.findById(alice.id)!!.disabled)
    }

    @Test
    fun `the app page suggests PKCE for a client that sends it`(): Unit = testApplication {
        val client = http()
        assertFalse(client.page("/admin/apps/${legacyClient.id}", admin).bodyAsText().contains("This app sends PKCE"))
        client.get("/authorize?response_type=code&client_id=${legacyClient.id}&redirect_uri=${URLEncoder.encode(legacyClient.redirectUris.single(), Charsets.UTF_8)}&scope=openid&code_challenge=$TEST_CHALLENGE&code_challenge_method=S256")
        assertContains(client.page("/admin/apps/${legacyClient.id}", admin).bodyAsText(), "This app sends PKCE")
        assertContains(client.page("/admin/apps", admin).bodyAsText(), "everyone")
    }

    @Test
    fun `a user outside the allowed groups is sent back with access_denied and it is logged`(): Unit = testApplication {
        val client = http()
        val url = "/authorize?response_type=code&client_id=${familyClient.id}&redirect_uri=${URLEncoder.encode(familyClient.redirectUris.single(), Charsets.UTF_8)}" +
            "&scope=openid&state=s&code_challenge=$TEST_CHALLENGE&code_challenge_method=S256"
        val response = client.get(url) { header(HttpHeaders.Cookie, cookie(alice)) }
        assertContains(response.headers[HttpHeaders.Location].orEmpty(), "error=access_denied")
        val entry = services.audit.query().entries.first()
        assertEquals(AuditAction.ACCESS_DENIED_GROUP, entry.action)
        assertEquals("Photos", entry.app)
    }

    @Test
    fun `the activity page filters and pages`(): Unit = testApplication {
        val client = http()
        repeat(30) { services.audit.record(AuditAction.LOGIN, actor = "alice") }
        services.audit.record(AuditAction.USER_DISABLED, actor = "root", target = "bob")
        val all = client.page("/admin/activity", admin).bodyAsText()
        assertContains(all, "of 31")
        assertContains(all, "Older")
        val filtered = client.page("/admin/activity?user=bob&event=admin&period=24h", admin).bodyAsText()
        assertContains(filtered, "of 1")
        assertContains(filtered, "Account disabled")
    }

    @Test
    fun `signing out is logged and ends the session`(): Unit = testApplication {
        val client = http()
        val session = services.sessions.create(alice.id)
        val response = client.submitForm("/logout", parameters { }) {
            header(HttpHeaders.Cookie, "$SESSION_COOKIE=$session")
            header(HttpHeaders.Origin, origin)
        }
        assertEquals("/login?notice=logged-out", response.headers[HttpHeaders.Location])
        assertNull(services.sessions.resolve(session))
        assertEquals(AuditAction.LOGOUT, services.audit.query().entries.first().action)
    }

    @Test
    fun `the logout page allows only the registered target of the app as form target`(): Unit = testApplication {
        val local = testServices(clock, clients = testClients.map {
            if (it.id == "app") it.copy(postLogoutRedirectUris = listOf("https://app.example.com/bye")) else it
        })
        application { kodic(local) }
        val allowed = client.get("/logout?client_id=app&post_logout_redirect_uri=${URLEncoder.encode("https://app.example.com/bye", Charsets.UTF_8)}")
        assertContains(allowed.headers["Content-Security-Policy"].orEmpty(), "form-action 'self' https://app.example.com;")
        val foreign = client.get("/logout?client_id=app&post_logout_redirect_uri=${URLEncoder.encode("https://evil.example/", Charsets.UTF_8)}")
        assertContains(foreign.headers["Content-Security-Policy"].orEmpty(), "form-action 'self';")
        assertContains(client.get("/login").headers["Content-Security-Policy"].orEmpty(), "form-action 'self';")
    }

    @Test
    fun `the logout page allows the scheme of a native app, not of a foreign one`(): Unit = testApplication {
        val targets = listOf("com.example.notes:/logout", "com.example.notes://logout")
        val local = testServices(clock, clients = testClients.map { if (it.id == "app") it.copy(postLogoutRedirectUris = targets) else it })
        application { kodic(local) }
        suspend fun policyFor(target: String) =
            client.get("/logout?client_id=app&post_logout_redirect_uri=${URLEncoder.encode(target, Charsets.UTF_8)}").headers["Content-Security-Policy"].orEmpty()
        targets.forEach { assertContains(policyFor(it), "form-action 'self' com.example.notes:;") }
        assertContains(policyFor("com.evil.app:/logout"), "form-action 'self';")
    }
}
