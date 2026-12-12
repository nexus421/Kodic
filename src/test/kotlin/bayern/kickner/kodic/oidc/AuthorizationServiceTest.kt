package bayern.kickner.kodic.oidc

import bayern.kickner.kodic.TEST_CHALLENGE
import bayern.kickner.kodic.TestClock
import bayern.kickner.kodic.confidentialClient
import bayern.kickner.kodic.familyClient
import bayern.kickner.kodic.legacyClient
import bayern.kickner.kodic.createTestUser
import bayern.kickner.kodic.publicClient
import bayern.kickner.kodic.session.ActiveSession
import bayern.kickner.kodic.tempDatabase
import bayern.kickner.kodic.user.UserRepository
import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

class AuthorizationServiceTest {

    private val clock = TestClock()
    private val db = tempDatabase()
    private val users = UserRepository(db, clock.function)
    private val hints = ClientHintRepository(db, clock.function)
    private val service = AuthorizationService(
        "https://auth.example.com",
        ClientRegistry(listOf(confidentialClient, publicClient, legacyClient, familyClient)),
        CodeRepository(db, clock = clock.function),
        hints,
        clock.function
    )

    private fun parameters(vararg overrides: Pair<String, String?>): Map<String, List<String>> {
        val base = mutableMapOf(
            "response_type" to "code",
            "client_id" to confidentialClient.id,
            "redirect_uri" to confidentialClient.redirectUris.single(),
            "scope" to "openid profile email",
            "state" to "xyz",
            "nonce" to "n-1",
            "code_challenge" to TEST_CHALLENGE,
            "code_challenge_method" to "S256"
        )
        overrides.forEach { (name, value) -> if (value == null) base.remove(name) else base[name] = value }
        return base.mapValues { listOf(it.value) }
    }

    @Test
    fun `an unknown client is shown, never redirected`() {
        assertIs<AuthorizeValidation.ShowError>(service.validate(parameters("client_id" to "nope")))
    }

    @Test
    fun `a redirect URI that differs only by a trailing slash is shown, never redirected`() {
        val result = service.validate(parameters("redirect_uri" to confidentialClient.redirectUris.single() + "/"))
        assertIs<AuthorizeValidation.ShowError>(result)
    }

    @Test
    fun `a missing PKCE challenge is redirected as invalid_request`() {
        val result = service.validate(parameters("code_challenge" to null))
        assertIs<AuthorizeValidation.RedirectError>(result)
        assertContains(result.location, "error=invalid_request")
        assertContains(result.location, "state=xyz")
        assertContains(result.location, "iss=https%3A%2F%2Fauth.example.com")
    }

    @Test
    fun `plain PKCE is rejected`() {
        val result = service.validate(parameters("code_challenge_method" to "plain"))
        assertIs<AuthorizeValidation.RedirectError>(result)
        assertContains(result.location, "error=invalid_request")
    }

    @Test
    fun `a scope without openid is rejected`() {
        val result = service.validate(parameters("scope" to "profile"))
        assertIs<AuthorizeValidation.RedirectError>(result)
        assertContains(result.location, "error=invalid_scope")
    }

    @Test
    fun `repeated parameters are rejected`() {
        val repeated = parameters() + ("state" to listOf("a", "b"))
        assertIs<AuthorizeValidation.RedirectError>(service.validate(repeated))
    }

    @Test
    fun `a valid request keeps only supported scopes`() {
        val result = service.validate(parameters("scope" to "openid email offline_access"))
        assertIs<AuthorizeValidation.Valid>(result)
        assertEquals(setOf("openid", "email"), result.request.scopes)
        assertEquals("n-1", result.request.nonce)
    }

    @Test
    fun `without session a login is needed, with prompt=none an error goes back`() {
        val request = (service.validate(parameters()) as AuthorizeValidation.Valid).request
        assertIs<AuthorizeDecision.Login>(service.decide(request, null))

        val silent = (service.validate(parameters("prompt" to "none")) as AuthorizeValidation.Valid).request
        val decision = service.decide(silent, null)
        assertIs<AuthorizeDecision.Redirect>(decision)
        assertContains(decision.location, "error=login_required")
    }

    @Test
    fun `a session gets a code, prompt=login and an exceeded max_age do not`() {
        val session = ActiveSession("s", users.createTestUser(), clock.now)
        val request = (service.validate(parameters()) as AuthorizeValidation.Valid).request
        val decision = service.decide(request, session)
        assertIs<AuthorizeDecision.Issued>(decision)
        assertTrue(decision.location.startsWith("https://app.example.com/callback?code="))

        val forced = (service.validate(parameters("prompt" to "login")) as AuthorizeValidation.Valid).request
        assertIs<AuthorizeDecision.Login>(service.decide(forced, session))

        clock.advance(10.minutes)
        val maxAge = (service.validate(parameters("max_age" to "300")) as AuthorizeValidation.Valid).request
        assertIs<AuthorizeDecision.Login>(service.decide(maxAge, session))
    }

    @Test
    fun `the way back after login drops prompt and max_age`() {
        val path = authorizePath(withoutReauthentication(parameters("prompt" to "login", "max_age" to "0")))
        assertTrue(path.startsWith("/authorize?"))
        assertTrue("prompt" !in path && "max_age" !in path)
    }

    @Test
    fun `a client with pkce off may skip PKCE and is remembered when it sends it anyway`() {
        val without = service.validate(parameters("client_id" to legacyClient.id, "redirect_uri" to legacyClient.redirectUris.single(), "code_challenge" to null, "code_challenge_method" to null))
        assertIs<AuthorizeValidation.Valid>(without)
        assertNull(without.request.codeChallenge)
        assertTrue(hints.clientsSendingPkce().isEmpty())

        val with = service.validate(parameters("client_id" to legacyClient.id, "redirect_uri" to legacyClient.redirectUris.single()))
        assertIs<AuthorizeValidation.Valid>(with)
        assertEquals(TEST_CHALLENGE, with.request.codeChallenge)
        assertEquals(setOf(legacyClient.id), hints.clientsSendingPkce())
    }

    @Test
    fun `a client with pkce off still gets plain and broken challenges rejected`() {
        val legacy = arrayOf("client_id" to legacyClient.id, "redirect_uri" to legacyClient.redirectUris.single())
        assertIs<AuthorizeValidation.RedirectError>(service.validate(parameters(*legacy, "code_challenge_method" to "plain")))
        assertIs<AuthorizeValidation.RedirectError>(service.validate(parameters(*legacy, "code_challenge" to "short")))
        assertIs<AuthorizeValidation.RedirectError>(service.validate(parameters(*legacy, "code_challenge" to null)))
    }

    @Test
    fun `a public client always needs PKCE`() {
        val result = service.validate(parameters("client_id" to publicClient.id, "redirect_uri" to publicClient.redirectUris.single(), "code_challenge" to null, "code_challenge_method" to null))
        assertIs<AuthorizeValidation.RedirectError>(result)
        assertContains(result.location, "error=invalid_request")
    }

    @Test
    fun `allowed groups keep other users out`() {
        val family = arrayOf("client_id" to familyClient.id, "redirect_uri" to familyClient.redirectUris.single())
        val request = (service.validate(parameters(*family)) as AuthorizeValidation.Valid).request

        val outsider = ActiveSession("s1", users.createTestUser("eve"), clock.now)
        val denied = service.decide(request, outsider)
        assertIs<AuthorizeDecision.Denied>(denied)
        assertContains(denied.location, "error=access_denied")
        assertContains(denied.location, "state=xyz")

        val member = ActiveSession("s2", users.createTestUser("mia", groups = setOf("family", "other")), clock.now)
        assertIs<AuthorizeDecision.Issued>(service.decide(request, member))
    }
}
