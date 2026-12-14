package bayern.kickner.kodic.web

import bayern.kickner.kodic.TEST_CHALLENGE
import bayern.kickner.kodic.TEST_SECRET
import bayern.kickner.kodic.TEST_VERIFIER
import bayern.kickner.kodic.config.RATE_LIMIT_PER_MINUTE
import bayern.kickner.kodic.confidentialClient
import bayern.kickner.kodic.createTestUser
import bayern.kickner.kodic.passkey.PASSKEY_TIMEOUT
import bayern.kickner.kodic.testServices
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.parameters
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OidcRoutesTest {

    private val services = testServices()
    private val redirectUri = confidentialClient.redirectUris.single()
    private val authorizeUrl = "/authorize?response_type=code&client_id=${confidentialClient.id}" +
        "&redirect_uri=${URLEncoder.encode(redirectUri, Charsets.UTF_8)}&scope=openid%20profile&state=s1" +
        "&code_challenge=$TEST_CHALLENGE&code_challenge_method=S256"

    @Test
    fun `discovery lists only S256`(): Unit = testApplication {
        application { kodic(services) }
        val document = Json.parseToJsonElement(client.get("/.well-known/openid-configuration").bodyAsText()).jsonObject
        assertEquals("http://localhost:8090", document["issuer"]!!.jsonPrimitive.content)
        assertEquals(listOf("S256"), document["code_challenge_methods_supported"]!!.jsonArray.map { it.jsonPrimitive.content })
    }

    @Test
    fun `security headers are set`(): Unit = testApplication {
        application { kodic(services) }
        val response = client.get("/login")
        assertContains(response.headers["Content-Security-Policy"].orEmpty(), "frame-ancestors 'none'")
        assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
    }

    @Test
    fun `without session authorize sends to the login`(): Unit = testApplication {
        application { kodic(services) }
        val http = createClient { followRedirects = false }
        val response = http.get(authorizeUrl)
        assertEquals(HttpStatusCode.Found, response.status)
        assertTrue(response.headers[HttpHeaders.Location].orEmpty().startsWith("/login?return=%2Fauthorize%3F"))
    }

    @Test
    fun `an unknown client gets an error page`(): Unit = testApplication {
        application { kodic(services) }
        val response = createClient { followRedirects = false }.get(authorizeUrl.replace("client_id=app", "client_id=evil"))
        assertEquals(HttpStatusCode.BadRequest, response.status)
    }

    @Test
    fun `full code flow with a session`(): Unit = testApplication {
        application { kodic(services) }
        val http = createClient { followRedirects = false }
        val user = services.users.createTestUser(email = "alice@example.com")
        val cookie = services.sessions.create(user.id)

        val authorize = http.get(authorizeUrl) { header(HttpHeaders.Cookie, "$SESSION_COOKIE=$cookie") }
        val location = URI(authorize.headers[HttpHeaders.Location]!!)
        val query = location.rawQuery.split("&").associate { it.substringBefore("=") to URLDecoder.decode(it.substringAfter("="), Charsets.UTF_8) }
        assertEquals("s1", query["state"])
        assertEquals("http://localhost:8090", query["iss"])

        val token = http.submitForm(
            url = "/token",
            formParameters = parameters {
                append("grant_type", "authorization_code")
                append("code", query.getValue("code"))
                append("redirect_uri", redirectUri)
                append("code_verifier", TEST_VERIFIER)
                append("client_id", confidentialClient.id)
                append("client_secret", TEST_SECRET)
            }
        )
        assertEquals(HttpStatusCode.OK, token.status)
        val accessToken = Json.parseToJsonElement(token.bodyAsText()).jsonObject["access_token"]!!.jsonPrimitive.content

        val userInfo = Json.parseToJsonElement(
            http.get("/userinfo") { header(HttpHeaders.Authorization, "Bearer $accessToken") }.bodyAsText()
        ).jsonObject
        assertEquals(user.id, userInfo["sub"]!!.jsonPrimitive.content)
        assertEquals("alice", userInfo["preferred_username"]!!.jsonPrimitive.content)
    }

    @Test
    fun `userinfo without token is 401`(): Unit = testApplication {
        application { kodic(services) }
        val response = client.get("/userinfo")
        assertEquals(HttpStatusCode.Unauthorized, response.status)
        assertContains(response.headers[HttpHeaders.WWWAuthenticate].orEmpty(), "invalid_token")
    }

    @Test
    fun `form posts from another origin are rejected`(): Unit = testApplication {
        application { kodic(services) }
        val response = client.post("/login/start") { header(HttpHeaders.Origin, "https://evil.example.com") }
        assertEquals(HttpStatusCode.Forbidden, response.status)
    }

    @Test
    fun `the rate limit counts the address the proxy added`(): Unit = testApplication {
        application { kodic(services) }
        suspend fun start(forwardedFor: String) = client.post("/login/start") {
            header(HttpHeaders.Origin, services.config.origin)
            header("X-Forwarded-For", forwardedFor)
        }.status
        repeat(RATE_LIMIT_PER_MINUTE) { assertEquals(HttpStatusCode.OK, start("192.0.2.1, 198.51.100.7")) }
        assertEquals(HttpStatusCode.TooManyRequests, start("192.0.2.99, 198.51.100.7"))
        assertEquals(HttpStatusCode.OK, start("198.51.100.8"))
    }

    @Test
    fun `the passkey dialog gets a fixed timeout`(): Unit = testApplication {
        application { kodic(services) }
        val response = client.post("/login/start") { header(HttpHeaders.Origin, services.config.origin) }
        assertEquals(HttpStatusCode.OK, response.status)
        assertContains(response.bodyAsText(), "\"timeout\":${PASSKEY_TIMEOUT.inWholeMilliseconds}")
    }

    @Test
    fun `logout via GET only asks`(): Unit = testApplication {
        application { kodic(services) }
        val user = services.users.createTestUser()
        val cookie = services.sessions.create(user.id)
        client.get("/logout") { header(HttpHeaders.Cookie, "$SESSION_COOKIE=$cookie") }
        assertEquals(user.id, services.sessions.resolve(cookie)?.user?.id)
    }
}
