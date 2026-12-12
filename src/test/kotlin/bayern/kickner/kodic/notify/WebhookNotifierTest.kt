package bayern.kickner.kodic.notify

import bayern.kickner.kodic.TestClock
import bayern.kickner.kodic.audit.AuditAction
import bayern.kickner.kodic.audit.AuditLog
import bayern.kickner.kodic.config.WebhookConfig
import bayern.kickner.kodic.tempDir
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.plugins.HttpRequestRetry
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes

class WebhookNotifierTest {

    private val config = WebhookConfig("https://knot.example.com/hook", "secret-key")

    @Test
    fun `a failing hook is retried and the payload holds subject and body`(): Unit = runBlocking {
        val bodies = mutableListOf<String>()
        var calls = 0
        val engine = MockEngine { request ->
            calls++
            assertEquals("secret-key", request.headers["X-API-Key"])
            bodies += String(request.body.toByteArray())
            if (calls < 3) respond("down", HttpStatusCode.ServiceUnavailable) else respond("ok", HttpStatusCode.OK)
        }
        val client = HttpClient(engine) {
            install(HttpRequestRetry) {
                retryOnServerErrors(maxRetries = WEBHOOK_RETRIES)
                constantDelay(1)
            }
        }
        val notifier = WebhookNotifier(config, client, this)
        notifier.send(KodicEvent.UserCreated("alice"))!!.join()

        assertEquals(3, calls)
        val payload = Json.parseToJsonElement(bodies.last()).jsonObject
        assertEquals("Kodic: User created", payload["subject"]!!.jsonPrimitive.content)
        assertContains(payload["body"]!!.jsonPrimitive.content, "'alice'")
        assertFalse(bodies.last().contains("secret-key"))
    }

    @Test
    fun `without config nothing is sent`(): Unit = runBlocking {
        val engine = MockEngine { error("must not be called") }
        assertNull(WebhookNotifier(null, HttpClient(engine), this).send(KodicEvent.UserCreated("alice")))
    }

    @Test
    fun `failed logins are reported once per window, to the audit log as well`(): Unit = runBlocking {
        val clock = TestClock()
        var calls = 0
        val notifier = WebhookNotifier(config, HttpClient(MockEngine { calls++; respond("ok") }), this)
        val audit = AuditLog(tempDir(), clock.function)
        val aggregator = FailedLoginAggregator(notifier, audit, 15.minutes, clock.function)

        repeat(4) { aggregator.record("203.0.113.7") }
        aggregator.flush()
        assertEquals(0, audit.query().total, "window not over yet")
        clock.advance(16.minutes)
        aggregator.flush()
        aggregator.flush()

        val entry = audit.query().entries.single()
        assertEquals(AuditAction.LOGIN_FAILED, entry.action)
        assertContains(entry.detail!!, "4 attempt(s)")
        coroutineContext[kotlinx.coroutines.Job]!!.children.forEach { it.join() }
        assertEquals(1, calls)
    }
}
