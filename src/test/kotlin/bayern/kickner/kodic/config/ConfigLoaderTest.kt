package bayern.kickner.kodic.config

import bayern.kickner.kodic.ResultOf2
import kotlin.io.path.createTempDirectory
import kotlin.io.path.writeText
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
          "webhook": { "url": "https://knot.example.com/hook", "apiKey": "key" }
        }
    """.trimIndent()

    @Test
    fun `a valid config is accepted`() {
        val result = parseConfig(valid, "test")
        assertIs<ResultOf2.Success<AppConfig>>(result)
        assertEquals("https://knot.example.com/hook", result.value.webhook?.url)
    }

    @Test
    fun `all problems are reported at once and secrets stay out`() {
        val text = """
            {
              "issuer": "http://auth.example.com/",
              "port": 0,
              "webhook": { "url": "ftp://knot.example.com", "apiKey": "secret-api-key-value" }
            }
        """.trimIndent()
        val result = parseConfig(text, "test")
        assertIs<ResultOf2.Failure<String>>(result)
        val message = result.value
        assertContains(message, "issuer must use https")
        assertContains(message, "issuer must not have a path")
        assertContains(message, "port must be between")
        assertContains(message, "webhook.url must be an http or https URL")
        assertFalse(message.contains("secret-api-key-value"))
    }

    @Test
    fun `an unknown key is an error`() {
        val result = parseConfig("""{ "issuer": "https://auth.example.com", "isuer": "x" }""", "test")
        assertIs<ResultOf2.Failure<String>>(result)
    }

    @Test
    fun `the issuer is written the way browsers send the origin`() {
        assertContains((parseConfig("""{ "issuer": "https://Auth.example.com" }""", "test") as ResultOf2.Failure).value, "lowercase")
        assertContains((parseConfig("""{ "issuer": "https://auth.example.com:443" }""", "test") as ResultOf2.Failure).value, "default port")
        assertIs<ResultOf2.Success<AppConfig>>(parseConfig("""{ "issuer": "https://auth.example.com:8443" }""", "test"))
    }

    @Test
    fun `the webhook key leaves the machine only over https`() {
        fun config(url: String) = parseConfig("""{ "issuer": "https://auth.example.com", "webhook": { "url": "$url", "apiKey": "k" } }""", "test")
        assertContains((config("http://knot.example.com/hook") as ResultOf2.Failure).value, "webhook.url must use https")
        assertIs<ResultOf2.Success<AppConfig>>(config("http://127.0.0.1:8080/hook"))
        assertIs<ResultOf2.Success<AppConfig>>(config("https://knot.example.com/hook"))
    }

    @Test
    fun `http is fine for localhost`() {
        val result = parseConfig("""{ "issuer": "http://localhost:8090" }""", "test")
        assertIs<ResultOf2.Success<AppConfig>>(result)
        assertTrue(result.value.rpId == "localhost")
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
    fun `the removed fields are unknown keys now`() {
        for (key in listOf("accessTokenLifetimeMinutes", "idTokenLifetimeMinutes", "inviteLifetimeHours", "rateLimitPerMinute")) {
            val result = parseConfig("""{ "issuer": "https://auth.example.com", "$key": 5 }""", "test")
            assertIs<ResultOf2.Failure<String>>(result, key)
        }
        assertIs<ResultOf2.Failure<String>>(parseConfig("""{ "issuer": "https://auth.example.com", "trustForwardedHeaders": true }""", "test"))
    }

    @Test
    fun `the example config is valid`() {
        assertIs<ResultOf2.Success<AppConfig>>(loadConfig("config.example.json"))
        assertIs<ResultOf2.Success<AppConfig>>(loadConfig("deploy/config.docker.json"))
    }

    @Test
    fun `config=- reads the config from standard input`() {
        assertIs<ResultOf2.Success<AppConfig>>(loadConfig(CONFIG_FROM_STDIN, valid.byteInputStream()))
        val empty = loadConfig(CONFIG_FROM_STDIN, "".byteInputStream())
        assertIs<ResultOf2.Failure<String>>(empty)
        assertContains(empty.value, "on standard input is empty")
    }

    @Test
    fun `a missing and an unreadable config file are told apart`() {
        val dir = createTempDirectory()
        val missing = loadConfig(dir.resolve("config.json").toString())
        assertIs<ResultOf2.Failure<String>>(missing)
        assertContains(missing.value, "not found")

        val file = dir.resolve("config.json").apply { writeText(valid) }.toFile()
        file.setReadable(false, false)
        // root reads every file, there the case cannot be shown
        if (file.canRead().not()) {
            val unreadable = loadConfig(file.path)
            assertIs<ResultOf2.Failure<String>>(unreadable)
            assertContains(unreadable.value, "not readable")
        }
        file.setReadable(true)
    }
}
