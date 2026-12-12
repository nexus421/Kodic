package bayern.kickner.kodic.config

import bayern.kickner.kodic.ResultOf2
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class ConfigLoaderTest {

    private val valid = """
        {
          "issuer": "https://auth.example.com",
          "clients": [
            { "id": "grafana", "name": "Grafana", "secret": "0123456789abcdef0123456789abcdef", "redirectUris": ["https://grafana.example.com/login/generic_oauth"] },
            { "id": "immich-app", "name": "Immich App", "redirectUris": ["app.immich:///oauth-callback"] }
          ],
          "webhook": { "url": "https://knot.example.com/hook", "apiKey": "key" }
        }
    """.trimIndent()

    @Test
    fun `a valid config is accepted`() {
        val result = parseConfig(valid, "test")
        assertIs<ResultOf2.Success<AppConfig>>(result)
        assertTrue(result.value.clients.last().isPublic)
    }

    @Test
    fun `all problems are reported at once and secrets stay out`() {
        val text = """
            {
              "issuer": "http://auth.example.com/",
              "clients": [
                { "id": "a", "name": "A", "secret": "short-secret-value", "redirectUris": ["http://app.example.com/cb"] },
                { "id": "a", "name": "B", "redirectUris": [] }
              ]
            }
        """.trimIndent()
        val result = parseConfig(text, "test")
        assertIs<ResultOf2.Failure<String>>(result)
        val message = result.value
        assertContains(message, "issuer must use https")
        assertContains(message, "issuer must not have a path")
        assertContains(message, "secret must be at least 32")
        assertContains(message, "must use https (http is only allowed for localhost)")
        assertContains(message, "redirectUris must not be empty")
        assertContains(message, "client id 'a' is not unique")
        assertFalse(message.contains("short-secret-value"))
    }

    @Test
    fun `an unknown key is an error`() {
        val result = parseConfig("""{ "issuer": "https://auth.example.com", "isuer": "x" }""", "test")
        assertIs<ResultOf2.Failure<String>>(result)
    }

    @Test
    fun `http is fine for localhost`() {
        val result = parseConfig("""{ "issuer": "http://localhost:8090" }""", "test")
        assertIs<ResultOf2.Success<AppConfig>>(result)
        assertTrue(result.value.rpId == "localhost")
    }

    @Test
    fun `a redirect URI with fragment is rejected`() {
        val text = """{ "issuer": "https://a.example.com", "clients": [ { "id": "x", "name": "X", "redirectUris": ["https://x.example.com/cb#frag"] } ] }"""
        val result = parseConfig(text, "test")
        assertIs<ResultOf2.Failure<String>>(result)
        assertContains(result.value, "must not contain a fragment")
    }

    @Test
    fun `the session lasts 12 hours by default and the fixed values apply`() {
        val config = (parseConfig("""{ "issuer": "https://auth.example.com" }""", "test") as ResultOf2.Success).value
        assertEquals(12, config.sessionLifetimeHours)
        assertEquals(12.hours, config.sessionLifetime)
        assertEquals(60.minutes, config.accessTokenLifetime)
        assertEquals(60.minutes, config.idTokenLifetime)
        assertEquals(24.hours, config.inviteLifetime)
        assertEquals(20, config.rateLimitPerMinute)
    }

    @Test
    fun `a session longer than 24 hours or shorter than 1 hour is rejected`() {
        for (hours in listOf(0, 25, 168)) {
            val result = parseConfig("""{ "issuer": "https://auth.example.com", "sessionLifetimeHours": $hours }""", "test")
            assertIs<ResultOf2.Failure<String>>(result, "$hours hours")
            assertContains(result.value, "sessionLifetimeHours must be between 1 and 24")
        }
        assertIs<ResultOf2.Success<AppConfig>>(parseConfig("""{ "issuer": "https://auth.example.com", "sessionLifetimeHours": 24 }""", "test"))
    }

    @Test
    fun `the removed lifetime fields are unknown keys now`() {
        for (key in listOf("accessTokenLifetimeMinutes", "idTokenLifetimeMinutes", "inviteLifetimeHours", "rateLimitPerMinute")) {
            val result = parseConfig("""{ "issuer": "https://auth.example.com", "$key": 5 }""", "test")
            assertIs<ResultOf2.Failure<String>>(result, key)
        }
    }

    @Test
    fun `the example config is valid`() {
        assertIs<ResultOf2.Success<AppConfig>>(loadConfig("config.example.json"))
    }

    @Test
    fun `pkce can only be switched off for a client with secret, groups must be valid`() {
        val text = """{ "issuer": "https://auth.example.com", "clients": [
            { "id": "a", "name": "A", "pkce": false, "redirectUris": ["https://a.example.com/cb"] },
            { "id": "b", "name": "B", "secret": "0123456789abcdef0123456789abcdef", "pkce": false, "allowedGroups": ["family", "Bad Group"], "redirectUris": ["https://b.example.com/cb"] }
        ] }"""
        val message = (parseConfig(text, "test") as ResultOf2.Failure).value
        assertContains(message, "clients[0] ('a'): pkce can only be switched off for a client with secret")
        assertContains(message, "allowed group 'Bad Group'")
        assertFalse(message.contains("clients[1] ('b'): pkce"))
    }
}
