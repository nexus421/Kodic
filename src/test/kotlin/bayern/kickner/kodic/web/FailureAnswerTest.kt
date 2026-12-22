package bayern.kickner.kodic.web

import bayern.kickner.kodic.TestClock
import bayern.kickner.kodic.createTestUser
import bayern.kickner.kodic.testServices
import bayern.kickner.kodic.user.Profile
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CancellationException
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.sql.DriverManager
import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** What a visitor or an app gets when a request fails unexpectedly: a short answer, never the error itself. */
class FailureAnswerTest {
    private val services = testServices(TestClock())
    private val user = services.users.createTestUser("alice")

    private fun ApplicationTestBuilder.setUp() = application {
        kodic(services)
        routing {
            get("/change") { call.respondText(services.users.update(user.id, Profile("New name")).toString()) }
            post("/change") { call.respondText(services.users.update(user.id, Profile("New name")).toString()) }
            get("/broken") { error("secret detail") }
        }
    }

    /** Runs [block] while another connection holds SQLite's write lock. */
    private suspend fun whileLocked(block: suspend () -> Unit) {
        val file = transaction(services.db) { exec("PRAGMA database_list") { it.next(); it.getString("file") } }
        DriverManager.getConnection("jdbc:sqlite:$file").use { connection ->
            connection.createStatement().use { it.execute("BEGIN IMMEDIATE") }
            block()
        }
    }

    private suspend fun assertBusy(response: HttpResponse) {
        assertEquals(HttpStatusCode.ServiceUnavailable, response.status)
        assertEquals("1", response.headers[HttpHeaders.RetryAfter])
        assertContains(response.bodyAsText(), "Kodic is busy")
    }

    @Test
    fun `a busy database gives a short page, the next try works`(): Unit = testApplication {
        setUp()
        whileLocked {
            val response = client.get("/change")
            assertBusy(response)
            assertEquals(listOf("no-store"), response.headers.getAll(HttpHeaders.CacheControl))
            assertEquals(ContentType.Text.Html, response.contentType()?.withoutParameters())
        }
        assertEquals(HttpStatusCode.OK, client.get("/change").status)
    }

    @Test
    fun `a script gets the same answer as JSON`(): Unit = testApplication {
        setUp()
        whileLocked {
            val response = client.post("/change") { contentType(ContentType.Application.Json); setBody("{}") }
            assertBusy(response)
            assertEquals("""{"error":"Kodic is busy right now. Wait a moment and try again."}""", response.bodyAsText())
        }
    }

    @Test
    fun `any other error says so without details`(): Unit = testApplication {
        setUp()
        val response = client.get("/broken")
        assertEquals(HttpStatusCode.InternalServerError, response.status)
        assertContains(response.bodyAsText(), "Something went wrong")
        assertFalse("secret detail" in response.bodyAsText())
        assertEquals(listOf("no-store"), response.headers.getAll(HttpHeaders.CacheControl))
    }

    /** Answers `POST /token` as if it had failed with [cause]. */
    private fun ApplicationTestBuilder.failingToken(cause: Throwable) = application {
        routing { post("/token") { call.respondFailure(cause); if (call.response.status() == null) call.respondText("not answered") } }
    }

    @Test
    fun `an app gets an OAuth error when the database is busy`() {
        // 517 is SQLITE_BUSY_SNAPSHOT, a database error may also arrive wrapped
        listOf(SQLException("locked", null, 5), SQLException("snapshot", null, 517), IllegalStateException(SQLException("locked", null, 5))).forEach { cause ->
            testApplication {
                failingToken(cause)
                val response = client.post("/token")
                assertBusy(response)
                assertContains(response.bodyAsText(), "\"error\":\"temporarily_unavailable\"")
            }
        }
    }

    @Test
    fun `another database error does not count as busy`(): Unit = testApplication {
        failingToken(SQLException("secret detail", null, 19))
        val response = client.post("/token")
        assertEquals(HttpStatusCode.InternalServerError, response.status)
        assertEquals(null, response.headers[HttpHeaders.RetryAfter])
        assertContains(response.bodyAsText(), "\"error\":\"server_error\"")
        assertFalse("secret detail" in response.bodyAsText())
    }

    @Test
    fun `a request of somebody who is gone gets no answer`(): Unit = testApplication {
        failingToken(CancellationException("gone"))
        assertEquals("not answered", client.post("/token").bodyAsText())
    }

    @Test
    fun `a body above the limit is still refused with 413`(): Unit = testApplication {
        setUp()
        application { routing { post("/read") { call.respondText(call.receiveText()) } } }
        assertEquals(HttpStatusCode.PayloadTooLarge, client.post("/read") { header("X", "1"); setBody("x".repeat(70_000)) }.status)
    }
}
