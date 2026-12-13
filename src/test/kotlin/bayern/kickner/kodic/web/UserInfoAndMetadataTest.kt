package bayern.kickner.kodic.web

import bayern.kickner.kodic.TestClock
import bayern.kickner.kodic.confidentialClient
import bayern.kickner.kodic.createTestUser
import bayern.kickner.kodic.testServices
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.parameters
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/** `/userinfo`, discovery and `/jwks` over HTTP. */
class UserInfoAndMetadataTest {

    private val clock = TestClock()
    private val services = testServices(clock)
    private val alice = services.users.createTestUser(email = "alice@example.com", emailVerified = true, groups = setOf("family"))
    private val aliceCookie = services.sessions.create(alice.id)

    /** Runs [block] against Kodic with a client that does not follow redirects. */
    private fun routeTest(block: suspend (HttpClient) -> Unit): Unit = testApplication {
        application { kodic(services) }
        block(createClient { followRedirects = false })
    }

    /** An access token for the session [cookie] with [scope]. */
    private suspend fun HttpClient.accessToken(cookie: String = aliceCookie, scope: String = "openid profile email groups"): String =
        jsonOf(token(codeFor(cookie, authorizeParameters() + ("scope" to scope))))["access_token"]!!.jsonPrimitive.content

    private suspend fun HttpClient.userInfo(token: String): HttpResponse = get("/userinfo") { header(HttpHeaders.Authorization, "Bearer $token") }

    private fun assertInvalidToken(response: HttpResponse) {
        assertEquals(HttpStatusCode.Unauthorized, response.status)
        assertContains(response.headers[HttpHeaders.WWWAuthenticate].orEmpty(), "error=\"invalid_token\"")
    }

    @Test
    fun `userinfo answers GET and POST with the claims of the token's scopes`(): Unit = routeTest { http ->
        val token = http.accessToken()
        val viaPost = http.post("/userinfo") { header(HttpHeaders.Authorization, "bearer $token") }
        assertEquals(HttpStatusCode.OK, viaPost.status)
        val claims = jsonOf(viaPost)
        assertEquals(alice.id, claims["sub"]!!.jsonPrimitive.content)
        assertEquals("alice", claims["preferred_username"]!!.jsonPrimitive.content)
        assertEquals("Alice", claims["name"]!!.jsonPrimitive.content)
        assertEquals("alice@example.com", claims["email"]!!.jsonPrimitive.content)
        assertEquals("true", claims["email_verified"]!!.jsonPrimitive.content)
        assertEquals(listOf("family"), claims["groups"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(claims, jsonOf(http.userInfo(token)))
        assertFalse(claims.containsKey("acr") || claims.containsKey("amr"))
    }

    @Test
    fun `scope openid alone gives only sub`(): Unit = routeTest { http ->
        val claims = jsonOf(http.userInfo(http.accessToken(scope = "openid")))
        assertEquals(setOf("sub"), claims.keys)
    }

    @Test
    fun `a user without email gets no email claims`(): Unit = routeTest { http ->
        val bob = services.users.createTestUser(username = "bob")
        val claims = jsonOf(http.userInfo(http.accessToken(services.sessions.create(bob.id))))
        assertFalse(claims.containsKey("email"))
        assertFalse(claims.containsKey("email_verified"))
    }

    @Test
    fun `unknown, expired and other kinds of tokens are invalid_token`(): Unit = routeTest { http ->
        assertInvalidToken(http.userInfo("unknown"))
        assertInvalidToken(http.get("/userinfo") { header(HttpHeaders.Authorization, "Basic YXBwOnNlY3JldA==") })

        val token = http.accessToken()
        clock.advance(services.accessTokens.lifetime + 1.minutes)
        assertInvalidToken(http.userInfo(token))
    }

    @Test
    fun `a token in the form body is not accepted, only the header`(): Unit = routeTest { http ->
        val token = http.accessToken()
        assertInvalidToken(http.submitForm("/userinfo", parameters { append("access_token", token) }))
    }

    @Test
    fun `the claims parameter adds no claims beyond the scopes`(): Unit = routeTest { http ->
        val parameters = authorizeParameters() + ("scope" to "openid") + ("claims" to """{"userinfo":{"name":{"essential":true}}}""")
        val token = jsonOf(http.token(http.codeFor(aliceCookie, parameters)))["access_token"]!!.jsonPrimitive.content
        assertEquals(setOf("sub"), jsonOf(http.userInfo(token)).keys)
    }

    @Test
    fun `deleting the app ends its access tokens`(): Unit = routeTest { http ->
        val token = http.accessToken()
        services.clients.delete(confidentialClient.id)
        assertInvalidToken(http.userInfo(token))
    }

    @Test
    fun `discovery derives every endpoint from the issuer and lists the required metadata`(): Unit = routeTest { http ->
        val response = http.get("/.well-known/openid-configuration")
        assertTrue(response.headers[HttpHeaders.ContentType].orEmpty().startsWith("application/json"))
        val document = jsonOf(response)
        val issuer = services.config.issuer
        assertEquals(issuer, document["issuer"]!!.jsonPrimitive.content)
        mapOf(
            "authorization_endpoint" to "/authorize",
            "token_endpoint" to "/token",
            "userinfo_endpoint" to "/userinfo",
            "jwks_uri" to "/jwks",
            "end_session_endpoint" to "/logout"
        ).forEach { (name, path) -> assertEquals(issuer + path, document[name]!!.jsonPrimitive.content, name) }

        fun list(name: String) = document[name]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("code"), list("response_types_supported"))
        assertEquals(listOf("public"), list("subject_types_supported"))
        assertEquals(listOf("RS256"), list("id_token_signing_alg_values_supported"))
        assertContains(list("scopes_supported"), "openid")
        assertTrue(list("claims_supported").containsAll(listOf("sub", "email", "groups", "acr", "amr")))
        assertEquals(listOf("phr"), list("acr_values_supported"))
        assertTrue(list("token_endpoint_auth_methods_supported").containsAll(listOf("client_secret_basic", "client_secret_post")))

        // The conformance suite skips its address, phone and request object tests because of these
        assertFalse(list("scopes_supported").any { it == "address" || it == "phone" })
        listOf("request_parameter_supported", "request_uri_parameter_supported", "claims_parameter_supported").forEach {
            assertEquals("false", document[it]!!.jsonPrimitive.content, it)
        }
    }

    @Test
    fun `jwks publishes the active key without any private part`(): Unit = routeTest { http ->
        val response = http.get("/jwks")
        assertTrue(response.headers[HttpHeaders.ContentType].orEmpty().startsWith("application/json"))
        val keys = jsonOf(response)["keys"]!!.jsonArray.map { it.jsonObject }
        assertContains(keys.map { it["kid"]!!.jsonPrimitive.content }, services.keys.active.keyID)
        keys.forEach { key ->
            assertEquals("RSA", key["kty"]!!.jsonPrimitive.content)
            listOf("d", "p", "q", "dp", "dq", "qi").forEach { assertFalse(key.containsKey(it), "private part $it published") }
        }
    }
}
