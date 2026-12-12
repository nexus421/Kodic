package bayern.kickner.kodic.oidc

import bayern.kickner.kodic.TEST_CHALLENGE
import bayern.kickner.kodic.TEST_SECRET
import bayern.kickner.kodic.TEST_VERIFIER
import bayern.kickner.kodic.TestClock
import bayern.kickner.kodic.confidentialClient
import bayern.kickner.kodic.createTestUser
import bayern.kickner.kodic.legacyClient
import bayern.kickner.kodic.publicClient
import bayern.kickner.kodic.seed
import bayern.kickner.kodic.security.s256Challenge
import bayern.kickner.kodic.tempDatabase
import bayern.kickner.kodic.tempSigningKeys
import bayern.kickner.kodic.user.UserRepository
import com.nimbusds.jose.crypto.RSASSAVerifier
import com.nimbusds.jwt.SignedJWT
import bayern.kickner.kodic.ResultOf2
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class TokenServiceTest {

    private val clock = TestClock()
    private val db = tempDatabase()
    private val users = UserRepository(db, clock.function)
    private val keys = tempSigningKeys(clock)
    private val key get() = keys.active
    private val codes = CodeRepository(db, clock = clock.function)
    private val accessTokens = AccessTokenRepository(db, 60.minutes, clock.function)
    private val service = TokenService(
        ClientRepository(db, clock.function).seed(listOf(confidentialClient, publicClient, legacyClient)),
        codes,
        accessTokens,
        IdTokenFactory("https://auth.example.com", keys, 60.minutes, clock.function),
        users
    )
    private val user = users.createTestUser(email = "alice@example.com")

    private fun issueCode(
        clientId: String = confidentialClient.id,
        redirectUri: String = confidentialClient.redirectUris.single(),
        challenge: String? = TEST_CHALLENGE,
        scopes: Set<String> = setOf("openid", "profile", "email")
    ) = codes.issue(clientId, user.id, redirectUri, scopes, "n-1", challenge, clock.now)

    private fun request(
        code: String,
        verifier: String? = TEST_VERIFIER,
        secret: String? = TEST_SECRET,
        clientId: String = confidentialClient.id,
        redirectUri: String = confidentialClient.redirectUris.single()
    ) = TokenRequest("authorization_code", code, redirectUri, verifier, clientId, secret)

    @Test
    fun `the RFC 7636 example verifier matches its challenge`() {
        assertEquals(TEST_CHALLENGE, s256Challenge(TEST_VERIFIER))
    }

    @Test
    fun `a valid exchange returns a signed ID token with the expected claims`() {
        val result = service.exchange(request(issueCode()))
        assertIs<ResultOf2.Success<TokenGrant>>(result)

        val idToken = SignedJWT.parse(result.value.body["id_token"]!!.jsonPrimitive.content)
        assertTrue(idToken.verify(RSASSAVerifier(key.toRSAPublicKey())))
        val claims = idToken.jwtClaimsSet
        assertEquals("https://auth.example.com", claims.issuer)
        assertEquals(listOf(confidentialClient.id), claims.audience)
        assertEquals(user.id, claims.subject)
        assertEquals("n-1", claims.getStringClaim("nonce"))
        assertEquals("alice", claims.getStringClaim("preferred_username"))
        assertEquals("alice@example.com", claims.getStringClaim("email"))

        val accessToken = result.value.body["access_token"]!!.jsonPrimitive.content
        assertNotNull(accessTokens.resolve(accessToken))
    }

    @Test
    fun `a wrong verifier fails`() {
        val result = service.exchange(request(issueCode(), verifier = "x".repeat(43)))
        assertIs<ResultOf2.Failure<OAuthError>>(result)
        assertEquals("invalid_grant", result.value.code)
    }

    @Test
    fun `a replayed code fails and revokes the first access token`() {
        val code = issueCode()
        val first = service.exchange(request(code)) as ResultOf2.Success
        val second = service.exchange(request(code))

        assertIs<ResultOf2.Failure<OAuthError>>(second)
        assertEquals("invalid_grant", second.value.code)
        assertNull(accessTokens.resolve(first.value.body["access_token"]!!.jsonPrimitive.content))
    }

    @Test
    fun `an expired code fails`() {
        val code = issueCode()
        clock.advance(61.seconds)
        val result = service.exchange(request(code))
        assertIs<ResultOf2.Failure<OAuthError>>(result)
        assertEquals("invalid_grant", result.value.code)
    }

    @Test
    fun `client authentication is enforced`() {
        val wrongSecret = service.exchange(request(issueCode(), secret = "w".repeat(40)))
        val noSecret = service.exchange(request(issueCode(), secret = null))
        val publicWithSecret = service.exchange(request(issueCode(publicClient.id, publicClient.redirectUris.single()), clientId = publicClient.id))

        listOf(wrongSecret, noSecret, publicWithSecret).forEach {
            assertIs<ResultOf2.Failure<OAuthError>>(it)
            assertEquals("invalid_client", it.value.code)
            assertEquals(401, it.value.status)
        }
    }

    @Test
    fun `a code for another redirect URI fails`() {
        val code = codes.issue(confidentialClient.id, user.id, "https://other.example.com/cb", setOf("openid"), null, TEST_CHALLENGE, clock.now)
        val result = service.exchange(request(code))
        assertIs<ResultOf2.Failure<OAuthError>>(result)
        assertEquals("invalid_grant", result.value.code)
    }

    @Test
    fun `a disabled user gets no tokens`() {
        val admin = users.createTestUser("root", isAdmin = true)
        val code = issueCode()
        users.setDisabled(user.id, disabled = true, actingUserId = admin.id)
        val result = service.exchange(request(code))
        assertIs<ResultOf2.Failure<OAuthError>>(result)
        assertEquals("invalid_grant", result.value.code)
    }

    @Test
    fun `claims follow the scopes`() {
        assertEquals(setOf("sub"), claimsFor(user, setOf("openid")).keys)
        assertEquals(setOf("sub", "preferred_username", "name"), claimsFor(user, setOf("openid", "profile")).keys)
        assertEquals(setOf("sub", "email", "email_verified"), claimsFor(user, setOf("openid", "email")).keys)
    }

    @Test
    fun `a code without challenge works without verifier and refuses a verifier`() {
        val legacyUri = legacyClient.redirectUris.single()
        val ok = service.exchange(request(issueCode(legacyClient.id, legacyUri, challenge = null), verifier = null, clientId = legacyClient.id, redirectUri = legacyUri))
        assertIs<ResultOf2.Success<TokenGrant>>(ok)

        val downgrade = service.exchange(request(issueCode(legacyClient.id, legacyUri, challenge = null), clientId = legacyClient.id, redirectUri = legacyUri))
        assertEquals("invalid_grant", (downgrade as ResultOf2.Failure).value.code)
    }

    @Test
    fun `a code with challenge needs the verifier`() {
        val result = service.exchange(request(issueCode(), verifier = null))
        assertEquals("invalid_grant", (result as ResultOf2.Failure).value.code)
    }

    @Test
    fun `email_verified and groups come from the user`() {
        val member = users.createTestUser("mia", email = "mia@example.com", emailVerified = true, groups = setOf("family", "admins"))
        val code = codes.issue(confidentialClient.id, member.id, confidentialClient.redirectUris.single(), setOf("openid", "email", "groups"), null, TEST_CHALLENGE, clock.now)
        val grant = (service.exchange(request(code)) as ResultOf2.Success).value
        val claims = SignedJWT.parse(grant.body["id_token"]!!.jsonPrimitive.content).jwtClaimsSet
        assertEquals(true, claims.getBooleanClaim("email_verified"))
        assertEquals(listOf("admins", "family"), claims.getStringListClaim("groups"))
        assertEquals(member.id, grant.user.id)

        val plain = claimsFor(user, setOf("openid", "email"))
        assertEquals(false, plain["email_verified"])
        assertNull(plain["groups"])
    }

    @Test
    fun `ID tokens carry the kid of the active key and verify against it`() {
        val idToken = SignedJWT.parse((service.exchange(request(issueCode())) as ResultOf2.Success).value.body["id_token"]!!.jsonPrimitive.content)
        assertEquals(keys.active.keyID, idToken.header.keyID)
        assertTrue(idToken.verify(RSASSAVerifier(keys.find(idToken.header.keyID)!!.toRSAPublicKey())))
    }
}
