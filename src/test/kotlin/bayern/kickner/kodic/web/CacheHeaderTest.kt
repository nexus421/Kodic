package bayern.kickner.kodic.web

import bayern.kickner.kodic.TestClock
import bayern.kickner.kodic.security.sha256Hex
import bayern.kickner.kodic.testServices
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `Cache-Control`: static files are cached only when they were served, everything else never. */
class CacheHeaderTest {

    private val services = testServices(TestClock())

    @Test
    fun `only a successful static answer may be cached`(): Unit = testApplication {
        application {
            kodic(services)
            // Stands in for a static file that cannot be read, for example after its JAR was deleted
            routing { get("/static/broken.css") { error("cannot read") } }
        }
        val http = createClient { followRedirects = false }

        val css = http.get("/static/kodic.css")
        assertEquals(HttpStatusCode.OK, css.status)
        assertEquals("public, max-age=3600", css.headers[HttpHeaders.CacheControl])

        val missing = http.get("/static/missing.css")
        assertEquals(HttpStatusCode.NotFound, missing.status)
        assertEquals("no-store", missing.headers[HttpHeaders.CacheControl])

        val broken = http.get("/static/broken.css")
        assertEquals(HttpStatusCode.InternalServerError, broken.status)
        assertEquals("no-store", broken.headers[HttpHeaders.CacheControl])

        assertEquals("no-store", http.get("/login").headers[HttpHeaders.CacheControl])
    }

    @Test
    fun `pages load stylesheet and script under an address of their content`(): Unit = testApplication {
        application { kodic(services) }
        val http = createClient { followRedirects = false }

        val page = http.get("/login").bodyAsText()
        listOf("kodic.css", "kodic.js").forEach { file ->
            val url = staticUrl(file)
            assertTrue("\"$url\"" in page, "$file is not linked as $url")
            val answer = http.get(url)
            assertEquals(HttpStatusCode.OK, answer.status)
            assertEquals("public, max-age=3600", answer.headers[HttpHeaders.CacheControl])
            // Other content gets another address, so browsers do not keep the old file after an update
            assertEquals("/static/$file?v=${sha256Hex(answer.bodyAsText()).take(12)}", url)
        }
    }
}
