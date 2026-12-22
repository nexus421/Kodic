package bayern.kickner.kodic.web

import bayern.kickner.klogger.KLogger
import bayern.kickner.klogger.staticLog
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.engine.defaultExceptionStatusCode
import io.ktor.server.request.contentType
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.response.header
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.sql.SQLException

private const val BUSY = "Kodic is busy right now. Wait a moment and try again."
private const val FAILED = "An unexpected error happened. Try again, and tell your admin if it stays."

/** SQLite's result code SQLITE_BUSY, extended codes keep it in the lowest byte. */
private const val SQLITE_BUSY = 5

/**
 * Answers a request that failed with [cause], instead of Ktor's 500 with the bare error text: 503 when the database
 * stayed busy, 500 for anything else. Scripts and apps get JSON, a browser a short page. Details only go to the log.
 *
 * Left to Ktor: a visitor who is gone, and errors it has an answer of its own for, like 413 for a body too large.
 */
suspend fun ApplicationCall.respondFailure(cause: Throwable) {
    if (cause is CancellationException || defaultExceptionStatusCode(cause) != null || response.isCommitted) {
        return response.header(HttpHeaders.CacheControl, "no-store")
    }
    val busy = generateSequence(cause) { it.cause }.take(10).any { it is SQLException && it.errorCode and 0xFF == SQLITE_BUSY }
    val path = request.path()
    staticLog(KLogger.Level.ERROR, "Web") { "${request.httpMethod.value} $path failed: ${cause.stackTraceToString()}" }
    val status = if (busy) HttpStatusCode.ServiceUnavailable else HttpStatusCode.InternalServerError
    val message = if (busy) BUSY else FAILED
    if (busy) response.header(HttpHeaders.RetryAfter, "1")
    when {
        path == "/token" || path == "/userinfo" -> respondJson(
            buildJsonObject {
                put("error", if (busy) "temporarily_unavailable" else "server_error")
                put("error_description", message)
            },
            status
        )
        request.contentType().match(ContentType.Application.Json) -> respondJsonError(message, status)
        else -> respondMessage(if (busy) "Just a moment" else "Something went wrong", message, status)
    }
}
