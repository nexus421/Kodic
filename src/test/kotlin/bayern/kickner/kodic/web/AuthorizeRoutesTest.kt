package bayern.kickner.kodic.web

import bayern.kickner.kodic.TEST_SECRET
import bayern.kickner.kodic.TestClock
import bayern.kickner.kodic.confidentialClient
import bayern.kickner.kodic.createTestUser
import bayern.kickner.kodic.oidc.Client
import bayern.kickner.kodic.security.sha256Hex
import bayern.kickner.kodic.testClients
import bayern.kickner.kodic.testServices
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.parameters
import io.ktor.client.HttpClient
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/** `/authorize` over HTTP: every way a request is refused, and the answers the conformance suite looks at. */
class AuthorizeRoutesTest {

    private val clock = TestClock()
    private val services = testServices(clock)
    private val user = services.users.createTestUser()
    private val cookie = services.sessions.create(user.id)

    /** Runs [block] against Kodic with a client that does not follow redirects. */
    private fun routeTest(block: suspend (HttpClient) -> Unit): Unit = testApplication {
        application { kodic(services) }
        block(createClient { followRedirects = false })
    }

    /** Asserts that [parameters] are sent back to the app's redirect URI as [error], with `state` and `iss`. */
    private suspend fun HttpClient.assertRedirectedError(parameters: Map<String, String>, error: String) {
        val response = authorize(cookie, parameters)
        assertEquals(HttpStatusCode.Found, response.status)
        assertTrue(response.headers[HttpHeaders.Location]!!.startsWith(confidentialClient.redirectUris.single() + "?"))
        val query = redirectQuery(response)
        assertEquals(error, query["error"])
        assertEquals("s1", query["state"])
        assertEquals(services.config.issuer, query["iss"])
        assertNull(query["code"])
    }

    @Test
    fun `a valid request with a session redirects with code, state and iss`(): Unit = routeTest { http ->
        val query = redirectQuery(http.authorize(cookie))
        assertNotNull(query["code"])
        assertEquals("s1", query["state"])
        assertEquals(services.config.issuer, query["iss"])
    }

    @Test
    fun `optional parameters Kodic does not support are ignored, the sign-in goes on`(): Unit = routeTest { http ->
        val optional = mapOf(
            "acr_values" to "1 2",
            "claims" to """{"userinfo":{"name":{"essential":true}}}""",
            "login_hint" to "buffy@example.com",
            "display" to "page",
            "ui_locales" to "de en"
        )
        val query = redirectQuery(http.authorize(cookie, authorizeParameters() + optional))
        assertNotNull(query["code"])
        assertNull(query["error"])
    }

    @Test
    fun `POST works like GET`(): Unit = routeTest { http ->
        val response = http.submitForm("/authorize", parameters { authorizeParameters().forEach { (name, value) -> append(name, value) } }) {
            header(HttpHeaders.Cookie, "$SESSION_COOKIE=$cookie")
        }
        assertEquals(HttpStatusCode.Found, response.status)
        assertNotNull(redirectQuery(response)["code"])
    }

    @Test
    fun `only response_type code is supported`(): Unit = routeTest { http ->
        http.assertRedirectedError(authorizeParameters() + ("response_type" to "token"), "unsupported_response_type")
        http.assertRedirectedError(authorizeParameters() + ("response_type" to "code id_token"), "unsupported_response_type")
        http.assertRedirectedError(authorizeParameters() - "response_type", "unsupported_response_type")
    }

    @Test
    fun `request objects and request URIs are refused`(): Unit = routeTest { http ->
        http.assertRedirectedError(authorizeParameters() + ("request" to "eyJhbGciOiJub25lIn0.e30."), "request_not_supported")
        http.assertRedirectedError(authorizeParameters() + ("request_uri" to "https://app.example.com/request.jwt"), "request_uri_not_supported")
    }

    @Test
    fun `only response_mode query is supported`(): Unit = routeTest { http ->
        http.assertRedirectedError(authorizeParameters() + ("response_mode" to "fragment"), "invalid_request")
        assertNotNull(redirectQuery(http.authorize(cookie, authorizeParameters() + ("response_mode" to "query")))["code"])
    }

    @Test
    fun `a scope without openid is refused`(): Unit = routeTest { http ->
        http.assertRedirectedError(authorizeParameters() + ("scope" to "profile email"), "invalid_scope")
    }

    @Test
    fun `prompt=none cannot be combined and max_age must be a non-negative number`(): Unit = routeTest { http ->
        http.assertRedirectedError(authorizeParameters() + ("prompt" to "none login"), "invalid_request")
        http.assertRedirectedError(authorizeParameters() + ("max_age" to "soon"), "invalid_request")
        http.assertRedirectedError(authorizeParameters() + ("max_age" to "-1"), "invalid_request")
    }

    @Test
    fun `prompt=none with a session issues the code without a login`(): Unit = routeTest { http ->
        val query = redirectQuery(http.authorize(cookie, authorizeParameters() + ("prompt" to "none")))
        assertNotNull(query["code"])
    }

    @Test
    fun `prompt=none without a session goes back as login_required`(): Unit = routeTest { http ->
        val response = http.get(authorizeUrl(authorizeParameters() + ("prompt" to "none")))
        val query = redirectQuery(response)
        assertEquals("login_required", query["error"])
        assertEquals("s1", query["state"])
    }

    @Test
    fun `prompt=login and an exceeded max_age send to the login, without the parameters on the way back`(): Unit = routeTest { http ->
        val login = http.authorize(cookie, authorizeParameters() + ("prompt" to "login"))
        val location = login.headers[HttpHeaders.Location]!!
        assertTrue(location.startsWith("/login?return="))
        assertFalse(location.contains("prompt"))

        clock.advance(2.minutes)
        val tooOld = http.authorize(cookie, authorizeParameters() + ("max_age" to "60"))
        assertTrue(tooOld.headers[HttpHeaders.Location]!!.startsWith("/login?return="))
        assertFalse(tooOld.headers[HttpHeaders.Location]!!.contains("max_age"))

        val fresh = http.authorize(cookie, authorizeParameters() + ("max_age" to "3600"))
        assertNotNull(redirectQuery(fresh)["code"])
    }

    @Test
    fun `an error without state carries no state`(): Unit = routeTest { http ->
        val query = redirectQuery(http.authorize(cookie, authorizeParameters() - "state" + ("response_type" to "token")))
        assertEquals("unsupported_response_type", query["error"])
        assertFalse(query.containsKey("state"))
        assertEquals(services.config.issuer, query["iss"])
    }

    @Test
    fun `a missing or unregistered redirect URI is shown, never redirected`(): Unit = routeTest { http ->
        val missing = http.authorize(cookie, authorizeParameters() - "redirect_uri")
        val foreign = http.authorize(cookie, authorizeParameters() + ("redirect_uri" to "https://evil.example.com/callback"))
        val missingClient = http.authorize(cookie, authorizeParameters() - "client_id")
        listOf(missing, foreign, missingClient).forEach {
            assertEquals(HttpStatusCode.BadRequest, it.status)
            assertNull(it.headers[HttpHeaders.Location])
        }
    }

    @Test
    fun `a repeated client_id is shown, a repeated state goes back to the app`(): Unit = routeTest { http ->
        val base = authorizeUrl(authorizeParameters())
        val repeatedClient = http.get("$base&client_id=other") { header(HttpHeaders.Cookie, "$SESSION_COOKIE=$cookie") }
        assertEquals(HttpStatusCode.BadRequest, repeatedClient.status)
        assertNull(repeatedClient.headers[HttpHeaders.Location])

        val repeatedState = http.get("$base&state=s2") { header(HttpHeaders.Cookie, "$SESSION_COOKIE=$cookie") }
        assertEquals("invalid_request", redirectQuery(repeatedState)["error"])
    }

    @Test
    fun `a redirect URI with a query keeps it and gets the code appended`(): Unit = testApplication {
        val withQuery = Client("tenant", "Tenant", sha256Hex(TEST_SECRET), redirectUris = listOf("https://tenant.example.com/cb?tenant=1"))
        val local = testServices(clock, clients = testClients + withQuery)
        val localCookie = local.sessions.create(local.users.createTestUser().id)
        application { kodic(local) }
        val response = createClient { followRedirects = false }.authorize(localCookie, authorizeParameters(withQuery))
        assertTrue(response.headers[HttpHeaders.Location]!!.startsWith("https://tenant.example.com/cb?tenant=1&code="))
    }
}
