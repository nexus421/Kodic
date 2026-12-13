package bayern.kickner.kodic.web

import bayern.kickner.kodic.TestClock
import bayern.kickner.kodic.confidentialClient
import bayern.kickner.kodic.createTestUser
import bayern.kickner.kodic.oidc.IdTokenFactory
import bayern.kickner.kodic.oidc.SigningKeys
import bayern.kickner.kodic.tempSigningKeys
import bayern.kickner.kodic.testClients
import bayern.kickner.kodic.testServices
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.parameters
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.hours

/** RP-initiated logout over HTTP: origin check, the way back to the app and `id_token_hint`. */
class LogoutRoutesTest {

    private val bye = "https://app.example.com/bye"
    private val clock = TestClock()
    private val services = testServices(clock, clients = testClients.map {
        if (it.id == confidentialClient.id) it.copy(postLogoutRedirectUris = listOf(bye)) else it
    })
    private val user = services.users.createTestUser()
    private val cookie = services.sessions.create(user.id)

    /** Runs [block] against Kodic with a client that does not follow redirects. */
    private fun routeTest(block: suspend (HttpClient) -> Unit): Unit = testApplication {
        application { kodic(services) }
        block(createClient { followRedirects = false })
    }

    /** Posts the logout form with [form] from [origin]. */
    private suspend fun HttpClient.logout(form: Map<String, String>, origin: String = services.config.origin): HttpResponse =
        submitForm("/logout", parameters { form.forEach { (name, value) -> append(name, value) } }) {
            header(HttpHeaders.Cookie, "$SESSION_COOKIE=$cookie")
            header(HttpHeaders.Origin, origin)
        }

    /** An ID token for [user] and the app, signed with [keys] for [issuer]. */
    private fun idToken(keys: SigningKeys = services.keys, issuer: String = services.config.issuer): String =
        IdTokenFactory(issuer, keys, 1.hours, clock.function).create(user, confidentialClient.id, setOf("openid"), null, clock.now)

    @Test
    fun `a logout from another origin is refused and keeps the session`(): Unit = routeTest { http ->
        val response = http.logout(mapOf(), origin = "https://evil.example.com")
        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertNotNull(services.sessions.resolve(cookie))
    }

    @Test
    fun `a registered target gets the user back with state`(): Unit = routeTest { http ->
        val response = http.logout(mapOf("client_id" to confidentialClient.id, "post_logout_redirect_uri" to bye, "state" to "x1"))
        assertEquals("$bye?state=x1", response.headers[HttpHeaders.Location])
        assertNull(services.sessions.resolve(cookie))
    }

    @Test
    fun `an unregistered target or an unknown client ends on the login page`(): Unit = routeTest { http ->
        val foreign = http.logout(mapOf("client_id" to confidentialClient.id, "post_logout_redirect_uri" to "https://evil.example.com/"))
        assertEquals("/login?notice=logged-out", foreign.headers[HttpHeaders.Location])
        val unknown = http.logout(mapOf("client_id" to "evil", "post_logout_redirect_uri" to bye))
        assertEquals("/login?notice=logged-out", unknown.headers[HttpHeaders.Location])
        val withoutClient = http.logout(mapOf("post_logout_redirect_uri" to bye))
        assertEquals("/login?notice=logged-out", withoutClient.headers[HttpHeaders.Location])
    }

    @Test
    fun `an id_token_hint names the client, also when it has expired`(): Unit = routeTest { http ->
        val hint = idToken()
        clock.advance(2.hours)
        val response = http.logout(mapOf("id_token_hint" to hint, "post_logout_redirect_uri" to bye))
        assertEquals(bye, response.headers[HttpHeaders.Location])
    }

    @Test
    fun `an id_token_hint with a foreign signature or issuer is ignored`(): Unit = routeTest { http ->
        val foreignKey = http.logout(mapOf("id_token_hint" to idToken(keys = tempSigningKeys(clock)), "post_logout_redirect_uri" to bye))
        assertEquals("/login?notice=logged-out", foreignKey.headers[HttpHeaders.Location])
        val foreignIssuer = http.logout(mapOf("id_token_hint" to idToken(issuer = "https://other.example.com"), "post_logout_redirect_uri" to bye))
        assertEquals("/login?notice=logged-out", foreignIssuer.headers[HttpHeaders.Location])
        val garbage = http.logout(mapOf("id_token_hint" to "not-a-jwt", "post_logout_redirect_uri" to bye))
        assertEquals("/login?notice=logged-out", garbage.headers[HttpHeaders.Location])
    }
}
