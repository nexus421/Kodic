package bayern.kickner.kodic.web

import bayern.kickner.kodic.TestClock
import bayern.kickner.kodic.confidentialClient
import bayern.kickner.kodic.createTestUser
import bayern.kickner.kodic.legacyClient
import bayern.kickner.kodic.testServices
import com.nimbusds.jose.JOSEObjectType
import com.nimbusds.jose.crypto.RSASSAVerifier
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jwt.SignedJWT
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.parameters
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** `/token` over HTTP: client authentication, every refused request, the headers and the ID token itself. */
class TokenRoutesTest {

    private val clock = TestClock()
    private val services = testServices(clock)
    private val user = services.users.createTestUser(email = "alice@example.com")
    private val cookie = services.sessions.create(user.id)

    /** Runs [block] against Kodic with a client that does not follow redirects. */
    private fun routeTest(block: suspend (HttpClient) -> Unit): Unit = testApplication {
        application { kodic(services) }
        block(createClient { followRedirects = false })
    }

    /** Asserts a JSON error answer with [status] and [error]. */
    private suspend fun assertError(response: HttpResponse, status: HttpStatusCode, error: String) {
        assertEquals(status, response.status, response.bodyAsText())
        assertEquals(error, jsonOf(response)["error"]!!.jsonPrimitive.content)
    }

    @Test
    fun `client_secret_basic works`(): Unit = routeTest { http ->
        val response = http.token(http.codeFor(cookie), mapOf("client_id" to null, "client_secret" to null), basicHeader(confidentialClient.id))
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
    }

    @Test
    fun `the answer has the token fields and is never cached`(): Unit = routeTest { http ->
        val response = http.token(http.codeFor(cookie))
        val body = jsonOf(response)
        assertEquals("Bearer", body["token_type"]!!.jsonPrimitive.content)
        assertEquals(services.accessTokens.lifetime.inWholeSeconds, body["expires_in"]!!.jsonPrimitive.long)
        assertEquals("openid profile email", body["scope"]!!.jsonPrimitive.content)
        assertTrue(body.containsKey("access_token") && body.containsKey("id_token"))
        assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
        assertEquals("no-cache", response.headers[HttpHeaders.Pragma])
        assertTrue(response.headers[HttpHeaders.ContentType].orEmpty().startsWith("application/json"))

        val error = http.token("unknown")
        assertEquals("no-store", error.headers[HttpHeaders.CacheControl])
        assertEquals("no-cache", error.headers[HttpHeaders.Pragma])
    }

    @Test
    fun `the ID token is complete and verifies against the published keys`(): Unit = routeTest { http ->
        val loginTime = clock.now
        clock.advance(30.seconds)
        val idToken = SignedJWT.parse(jsonOf(http.token(http.codeFor(cookie)))["id_token"]!!.jsonPrimitive.content)

        val jwks = JWKSet.parse(http.get("/jwks").bodyAsText())
        val key = jwks.getKeyByKeyId(idToken.header.keyID).toRSAKey()
        assertTrue(idToken.verify(RSASSAVerifier(key)))
        assertEquals(JOSEObjectType.JWT, idToken.header.type)

        val claims = idToken.jwtClaimsSet
        assertEquals(services.config.issuer, claims.issuer)
        assertEquals(listOf(confidentialClient.id), claims.audience)
        assertEquals(user.id, claims.subject)
        assertEquals("n1", claims.getStringClaim("nonce"))
        assertEquals(loginTime / 1000, claims.getLongClaim("auth_time"))
        assertEquals(clock.now / 1000, claims.issueTime.time / 1000)
        assertEquals(services.config.idTokenLifetime.inWholeSeconds, (claims.expirationTime.time - claims.issueTime.time) / 1000)
        assertEquals("alice@example.com", claims.getStringClaim("email"))
        assertEquals("phr", claims.getStringClaim("acr"))
        assertEquals(listOf("pop", "mfa"), claims.getStringListClaim("amr"))
    }

    @Test
    fun `requested acr_values do not change acr`(): Unit = routeTest { http ->
        val code = http.codeFor(cookie, authorizeParameters() + ("acr_values" to "1 2"))
        val idToken = SignedJWT.parse(jsonOf(http.token(code))["id_token"]!!.jsonPrimitive.content)
        assertEquals("phr", idToken.jwtClaimsSet.getStringClaim("acr"))
    }

    @Test
    fun `a request without nonce works and its ID token carries none`(): Unit = routeTest { http ->
        val code = http.codeFor(cookie, authorizeParameters() - "nonce")
        val idToken = SignedJWT.parse(jsonOf(http.token(code))["id_token"]!!.jsonPrimitive.content)
        assertNull(idToken.jwtClaimsSet.getClaim("nonce"))
    }

    @Test
    fun `a malformed Basic header is invalid_client with a Basic challenge`(): Unit = routeTest { http ->
        val response = http.token(http.codeFor(cookie), mapOf("client_secret" to null), "Basic !!!")
        assertError(response, HttpStatusCode.Unauthorized, "invalid_client")
        assertContains(response.headers[HttpHeaders.WWWAuthenticate].orEmpty(), "Basic")
    }

    @Test
    fun `a wrong secret via Basic is invalid_client with a Basic challenge`(): Unit = routeTest { http ->
        val response = http.token(http.codeFor(cookie), mapOf("client_id" to null, "client_secret" to null), basicHeader(confidentialClient.id, "w".repeat(40)))
        assertError(response, HttpStatusCode.Unauthorized, "invalid_client")
        assertContains(response.headers[HttpHeaders.WWWAuthenticate].orEmpty(), "Basic")
    }

    @Test
    fun `a wrong secret in the form is invalid_client`(): Unit = routeTest { http ->
        assertError(http.token(http.codeFor(cookie), mapOf("client_secret" to "w".repeat(40))), HttpStatusCode.Unauthorized, "invalid_client")
        assertError(http.token(http.codeFor(cookie), mapOf("client_id" to "evil")), HttpStatusCode.Unauthorized, "invalid_client")
    }

    @Test
    fun `Basic together with client_secret or another client_id is refused`(): Unit = routeTest { http ->
        assertError(http.token(http.codeFor(cookie), mapOf("client_id" to null), basicHeader(confidentialClient.id)), HttpStatusCode.BadRequest, "invalid_request")
        assertError(
            http.token(http.codeFor(cookie), mapOf("client_id" to legacyClient.id, "client_secret" to null), basicHeader(confidentialClient.id)),
            HttpStatusCode.BadRequest,
            "invalid_request"
        )
    }

    @Test
    fun `repeated parameters are refused`(): Unit = routeTest { http ->
        val code = http.codeFor(cookie)
        val response = http.submitForm(
            url = "/token",
            formParameters = parameters {
                append("grant_type", "authorization_code")
                append("code", code)
                append("code", code)
                append("redirect_uri", confidentialClient.redirectUris.single())
            }
        )
        assertError(response, HttpStatusCode.BadRequest, "invalid_request")
    }

    @Test
    fun `only the authorization_code grant is supported`(): Unit = routeTest { http ->
        assertError(http.token(http.codeFor(cookie), mapOf("grant_type" to "refresh_token")), HttpStatusCode.BadRequest, "unsupported_grant_type")
        assertError(http.token(http.codeFor(cookie), mapOf("grant_type" to null)), HttpStatusCode.BadRequest, "unsupported_grant_type")
    }

    @Test
    fun `missing code, missing redirect URI and a malformed verifier are invalid_request`(): Unit = routeTest { http ->
        assertError(http.token(null), HttpStatusCode.BadRequest, "invalid_request")
        assertError(http.token(http.codeFor(cookie), mapOf("redirect_uri" to null)), HttpStatusCode.BadRequest, "invalid_request")
        assertError(http.token(http.codeFor(cookie), mapOf("code_verifier" to "too-short")), HttpStatusCode.BadRequest, "invalid_request")
    }

    @Test
    fun `unknown, foreign and replayed codes are invalid_grant`(): Unit = routeTest { http ->
        assertError(http.token("unknown"), HttpStatusCode.BadRequest, "invalid_grant")

        val code = http.codeFor(cookie)
        val foreignClient = http.token(code, mapOf("client_id" to legacyClient.id))
        assertError(foreignClient, HttpStatusCode.BadRequest, "invalid_grant")

        val used = http.codeFor(cookie)
        val first = http.token(used)
        assertEquals(HttpStatusCode.OK, first.status)
        assertError(http.token(used), HttpStatusCode.BadRequest, "invalid_grant")
    }

    @Test
    fun `a replayed code revokes the access token of the first exchange`(): Unit = routeTest { http ->
        val code = http.codeFor(cookie)
        val accessToken = jsonOf(http.token(code))["access_token"]!!.jsonPrimitive.content
        http.token(code)
        val userInfo = http.get("/userinfo") { header(HttpHeaders.Authorization, "Bearer $accessToken") }
        assertEquals(HttpStatusCode.Unauthorized, userInfo.status)
    }

    @Test
    fun `the token endpoint is rate limited per address`(): Unit = routeTest { http ->
        val statuses = (1..30).map { http.token("unknown").status }
        assertEquals(HttpStatusCode.BadRequest, statuses.first())
        assertEquals(HttpStatusCode.TooManyRequests, statuses.last())
    }
}
