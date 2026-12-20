package bayern.kickner.kodic.oidc

import bayern.kickner.kodic.ResultOf2
import bayern.kickner.kodic.TestClock
import bayern.kickner.kodic.security.sha256Hex
import bayern.kickner.kodic.tempDatabase
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ClientRepositoryTest {

    private val clock = TestClock()
    private val clients = ClientRepository(tempDatabase(), clock.function)
    private val dirl = ClientSettings("Dirl", listOf("https://dirl.example.com/auth/callback"))

    private fun created(settings: ClientSettings = dirl, confidential: Boolean = true) =
        (clients.create(settings, confidential) as ResultOf2.Success).value

    @Test
    fun `a confidential app gets a generated secret that is stored only as hash`() {
        val created = created()
        val secret = assertNotNull(created.secret)
        assertTrue(secret.matches("[A-Za-z0-9]{48}".toRegex()), secret)
        assertEquals("dirl", created.client.id)
        assertEquals(sha256Hex(secret), clients.find("dirl")!!.secretHash)
        assertIs<ResultOf2.Success<Client>>(clients.authenticate("dirl", secret))
        assertIs<ResultOf2.Failure<OAuthError>>(clients.authenticate("dirl", sha256Hex(secret)))
        assertIs<ResultOf2.Failure<OAuthError>>(clients.authenticate("dirl", null))
    }

    @Test
    fun `a public app has no secret and always needs PKCE`() {
        val created = created(dirl.copy(name = "Dirl SPA"), confidential = false)
        assertNull(created.secret)
        assertTrue(created.client.isPublic)
        assertIs<ResultOf2.Success<Client>>(clients.authenticate(created.client.id, null))
        val result = clients.create(dirl.copy(name = "Old SPA", pkce = false), confidential = false)
        assertEquals(ClientError.PkceRequired, (result as ResultOf2.Failure).value)
        assertEquals(ClientError.PkceRequired, (clients.update(created.client.id, dirl.copy(pkce = false)) as ResultOf2.Failure).value)
    }

    @Test
    fun `client IDs come from the name and stay unique`() {
        assertEquals("dirl", created().client.id)
        assertEquals("dirl-2", created().client.id)
        assertEquals("my-dirl-home", uniqueId("  My Dirl (Home)!", emptySet()))
        assertEquals("app", uniqueId("äöü", emptySet()))
    }

    @Test
    fun `bad input is rejected with a message`() {
        fun problem(settings: ClientSettings) = (clients.create(settings, true) as ResultOf2.Failure).value
        assertEquals(ClientError.InvalidName, problem(dirl.copy(name = "  ")))
        assertEquals(ClientError.NoRedirectUri, problem(dirl.copy(redirectUris = listOf("", " "))))
        assertContains(problem(dirl.copy(redirectUris = listOf("http://dirl.example.com/cb"))).message, "must use https")
        assertContains(problem(dirl.copy(redirectUris = listOf("https://dirl.example.com/cb#x"))).message, "fragment")
        assertContains(problem(dirl.copy(redirectUris = listOf("HTTP://dirl.example.com/cb"))).message, "must use https")
        listOf("javascript:alert(1)", "data:text/html,x", "VBScript:x", "file:///etc/passwd").forEach {
            assertContains(problem(dirl.copy(redirectUris = listOf(it))).message, "must not use")
        }
        assertContains(problem(dirl.copy(redirectUris = listOf("/auth/callback"))).message, "full address")
        assertEquals(ClientError.InvalidGroup, problem(dirl.copy(allowedGroups = setOf("Bad Group"))))
        assertIs<ResultOf2.Success<ClientWithSecret>>(clients.create(dirl.copy(redirectUris = listOf("http://127.0.0.1:9000/cb", "app.dirl:/cb")), true))
    }

    @Test
    fun `always asking for the passkey is off by default and is stored`() {
        assertEquals(false, created().client.alwaysPasskey)
        assertEquals(false, clients.find("dirl")!!.alwaysPasskey)
        assertEquals(true, (clients.update("dirl", dirl.copy(alwaysPasskey = true)) as ResultOf2.Success).value.alwaysPasskey)
        assertEquals(false, (clients.update("dirl", dirl) as ResultOf2.Success).value.alwaysPasskey)
        created(dirl.copy(name = "Vault", alwaysPasskey = true))
        assertEquals(true, clients.find("vault")!!.alwaysPasskey)
    }

    @Test
    fun `update keeps the secret, renew replaces it, delete removes the app`() {
        val created = created()
        val updated = (clients.update("dirl", dirl.copy(name = "Dirl SSH", allowedGroups = setOf("admins"))) as ResultOf2.Success).value
        assertEquals("Dirl SSH", updated.name)
        assertEquals(listOf("admins"), updated.allowedGroups)
        assertEquals(created.client.secretHash, updated.secretHash)

        val renewed = (clients.renewSecret("dirl") as ResultOf2.Success).value
        assertNotEquals(created.secret, renewed.secret)
        assertIs<ResultOf2.Failure<OAuthError>>(clients.authenticate("dirl", created.secret))
        assertIs<ResultOf2.Success<Client>>(clients.authenticate("dirl", renewed.secret))

        assertIs<ResultOf2.Success<Client>>(clients.delete("dirl"))
        assertNull(clients.find("dirl"))
        assertEquals(ClientError.NotFound, (clients.delete("dirl") as ResultOf2.Failure).value)
    }

    @Test
    fun `a sign-in is remembered`() {
        created()
        clients.recordSignIn("dirl")
        assertEquals(clock.now, clients.find("dirl")!!.lastSignInAt)
    }
}
