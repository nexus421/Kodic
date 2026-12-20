package bayern.kickner.kodic.web

import bayern.kickner.kodic.TEST_SECRET
import bayern.kickner.kodic.TestClock
import bayern.kickner.kodic.confidentialClient
import bayern.kickner.kodic.createTestUser
import bayern.kickner.kodic.oidc.Client
import bayern.kickner.kodic.passkey.SoftPasskey
import bayern.kickner.kodic.passkey.passkeyOf
import bayern.kickner.kodic.security.sha256Hex
import bayern.kickner.kodic.testClients
import bayern.kickner.kodic.testServices
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import java.net.URLDecoder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

/**
 * An app with `alwaysPasskey`: a running session is not enough, whatever the request says. Sign-ins go through
 * `/login/finish` with a [SoftPasskey], so the way back to `/authorize` is the real one.
 */
class AlwaysPasskeyTest {

    private val strict = Client("vault", "Vault", sha256Hex(TEST_SECRET), alwaysPasskey = true, redirectUris = listOf("https://vault.example.com/callback"))
    private val clock = TestClock()
    private val services = testServices(clock, clients = testClients + strict)
    private val user = services.users.createTestUser()
    private val passkey = services.passkeyOf(user)

    private fun routeTest(block: suspend (HttpClient) -> Unit): Unit = testApplication {
        application { kodic(services) }
        block(createClient { followRedirects = false })
    }

    /** A session whose sign-in was two hours ago. */
    private fun oldSession(): String = services.sessions.create(user.id).also { clock.advance(2.hours) }

    private suspend fun HttpClient.open(path: String, cookie: String): HttpResponse = get(path) { header(HttpHeaders.Cookie, "$SESSION_COOKIE=$cookie") }

    /** The return path of a redirect to the login page. Fails when [response] is anything else. */
    private fun returnPathOf(response: HttpResponse): String {
        val location = assertNotNull(response.headers[HttpHeaders.Location])
        assertTrue(location.startsWith("/login?return="), "expected the login page, got $location")
        return URLDecoder.decode(location.substringAfter("/login?return="), Charsets.UTF_8)
    }

    private fun assertCode(response: HttpResponse, message: String? = null) = assertNotNull(redirectQuery(response)["code"], message)

    @Test
    fun `an old session needs the passkey, also without prompt and max_age`(): Unit = routeTest { http ->
        val cookie = oldSession()
        returnPathOf(http.authorize(cookie, authorizeParameters(strict)))
        returnPathOf(http.authorize(cookie, authorizeParameters(strict) + ("prompt" to "login")))
        returnPathOf(http.authorize(cookie, authorizeParameters(strict) + ("max_age" to "86400")))
    }

    @Test
    fun `the return URL gives a code only after the login, without a loop, and the old session ends`(): Unit = routeTest { http ->
        val cookie = oldSession()
        val back = returnPathOf(http.authorize(cookie, authorizeParameters(strict) + ("prompt" to "login")))
        returnPathOf(http.open(back, cookie))

        val login = http.signIn(services, passkey, back, cookie)
        assertEquals(back, login.redirect)
        assertCode(http.open(login.redirect, login.cookie))
        returnPathOf(http.authorize(cookie, authorizeParameters(confidentialClient)))
    }

    @Test
    fun `a sign-in counts for 60 seconds, not longer`(): Unit = routeTest { http ->
        val cookie = http.signIn(services, passkey, "/account").cookie
        clock.advance(60.seconds)
        assertCode(http.authorize(cookie, authorizeParameters(strict)))
        clock.advance(1.seconds)
        returnPathOf(http.authorize(cookie, authorizeParameters(strict)))
    }

    @Test
    fun `two tabs both get in after one login`(): Unit = routeTest { http ->
        val cookie = oldSession()
        val first = returnPathOf(http.authorize(cookie, authorizeParameters(strict) + ("state" to "tab1")))
        val second = returnPathOf(http.authorize(cookie, authorizeParameters(strict) + ("state" to "tab2")))
        val login = http.signIn(services, passkey, first, cookie)
        assertEquals("tab1", redirectQuery(http.open(first, login.cookie))["state"])
        assertEquals("tab2", redirectQuery(http.open(second, login.cookie))["state"])
        assertCode(http.open(second, login.cookie))
    }

    @Test
    fun `prompt=none is always login_required, even right after a login`(): Unit = routeTest { http ->
        val cookie = http.signIn(services, passkey, "/account").cookie
        val query = redirectQuery(http.authorize(cookie, authorizeParameters(strict) + ("prompt" to "none")))
        assertEquals("login_required", query["error"])
        assertEquals("s1", query["state"])
        assertNull(query["code"])
    }

    @Test
    fun `other apps keep the old session`(): Unit = routeTest { http ->
        val cookie = oldSession()
        returnPathOf(http.authorize(cookie, authorizeParameters(strict)))
        assertCode(http.authorize(cookie, authorizeParameters(confidentialClient)))
        assertCode(http.authorize(cookie, authorizeParameters(confidentialClient) + ("prompt" to "none")))
    }

    @Test
    fun `a copied session cannot get in with a passkey of its own`(): Unit = routeTest { http ->
        val stolen = oldSession()
        val thief = SoftPasskey()
        val start = http.postJson(services, "/account/passkeys/start", stolen, "{}")
        assertEquals(HttpStatusCode.Forbidden, start.status)
        assertFalse(http.postJson(services, "/account/passkeys/finish", stolen, "{}").status == HttpStatusCode.OK)

        val confirmation = http.confirm(services, stolen, thief)
        assertEquals(HttpStatusCode.BadRequest, confirmation.status, "a passkey Kodic does not know")
        val eve = services.users.createTestUser("eve")
        assertEquals(HttpStatusCode.BadRequest, http.confirm(services, stolen, services.passkeyOf(eve)).status, "a passkey of another account")
        assertEquals(1, services.passkeys.listForUser(user.id).size)
    }

    @Test
    fun `a confirmation is no new sign-in`(): Unit = routeTest { http ->
        val cookie = oldSession()
        assertEquals(HttpStatusCode.OK, http.confirm(services, cookie, passkey).status)
        returnPathOf(http.authorize(cookie, authorizeParameters(strict)))
    }
}
