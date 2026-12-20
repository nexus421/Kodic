package bayern.kickner.kodic.web

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.header
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Name of the session cookie. The `__Host-` prefix makes the browser insist on `Secure`, `Path=/` and no `Domain`,
 * so no subdomain can set or overwrite it.
 */
const val SESSION_COOKIE = "__Host-kodic_session"

/** The raw session cookie of this request. */
val ApplicationCall.sessionCookie: String? get() = request.cookies.rawCookies[SESSION_COOKIE]

/**
 * Sets the session cookie. Written as raw header: Ktor refuses `Secure` cookies on plain HTTP, but behind the
 * reverse proxy every request is plain HTTP while the browser sees HTTPS. `SameSite=Lax` (not `Strict`) because
 * `/authorize` is a top-level navigation from the app's site and must see the session.
 */
fun ApplicationCall.setSessionCookie(value: String, maxAgeSeconds: Long) {
    response.headers.append(HttpHeaders.SetCookie, "$SESSION_COOKIE=$value; Path=/; Max-Age=$maxAgeSeconds; Secure; HttpOnly; SameSite=Lax")
}

/** Removes the session cookie from the browser. */
fun ApplicationCall.clearSessionCookie() {
    response.headers.append(HttpHeaders.SetCookie, "$SESSION_COOKIE=; Path=/; Max-Age=0; Secure; HttpOnly; SameSite=Lax")
}

/**
 * Name of the cookie in which `kodic.js` sends the browser's time zone, for example `Europe/Berlin`. It only decides
 * how pages show times, so a wrong value does no harm.
 */
const val TIME_ZONE_COOKIE = "__Host-kodic_tz"

/** The zone called [name], the server's own zone when the name is missing or unknown. */
internal fun browserZone(name: String?): ZoneId = runCatching { ZoneId.of(name.orEmpty()) }.getOrElse { ZoneId.systemDefault() }

/** The zone of the browser that sent this call, see [TIME_ZONE_COOKIE]. */
internal fun ApplicationCall.browserZone(): ZoneId = browserZone(request.cookies.rawCookies[TIME_ZONE_COOKIE])

/** The current time in the browser's zone. Views show every time in the zone of this value. */
internal fun ApplicationCall.localNow(services: Services): ZonedDateTime = Instant.ofEpochMilli(services.clock()).atZone(browserZone())

/**
 * The client's address. Behind the reverse proxy the connection peer is always the proxy, so the last
 * `X-Forwarded-For` entry (the one the proxy added) is used. Without the header the connection peer counts. Only the
 * proxy may reach Kodic, anyone else could send the header himself.
 */
fun ApplicationCall.clientAddress(): String {
    val forwarded = request.header("X-Forwarded-For")?.split(",")?.lastOrNull()?.trim()?.ifEmpty { null }
    return forwarded ?: request.local.remoteAddress
}

/**
 * CSRF protection for state-changing requests: the browser's `Origin` must be Kodic's own. Browsers send it on
 * every `POST`, a missing header is rejected as well.
 */
fun ApplicationCall.isSameOrigin(origin: String): Boolean = request.header(HttpHeaders.Origin) == origin

/** Converts Ktor [Parameters] into a plain map, keeping repeated values. */
fun Parameters.toMultiMap(): Map<String, List<String>> = names().associateWith { getAll(it).orEmpty() }

/** Answers with a JSON document. */
suspend fun ApplicationCall.respondJson(json: JsonElement, status: HttpStatusCode = HttpStatusCode.OK) =
    respondText(json.toString(), ContentType.Application.Json, status)

/** Answers a script call with `{"error": message}`. */
suspend fun ApplicationCall.respondJsonError(message: String, status: HttpStatusCode = HttpStatusCode.BadRequest) =
    respondJson(buildJsonObject { put("error", message) }, status)

/** Reads a JSON object body, `null` when it is not one. */
suspend fun ApplicationCall.receiveJsonObject(): JsonObject? =
    runCatching { Json.parseToJsonElement(receiveText()).jsonObject }.getOrNull()

/** A string field of a JSON object, `null` when missing or not a string. */
fun JsonObject.string(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

/** The nested WebAuthn credential of a finish request, serialized for Yubico's parser. */
fun JsonObject.credentialJson(): String? = (this["credential"] as? JsonObject)?.toString()

/**
 * Turns the `return` parameter of the login into a safe target. Only Kodic's own authorization endpoint is
 * accepted, anything else (other sites, `//host`, other paths) becomes the account page.
 */
fun safeReturnPath(value: String?): String {
    val allowed = value != null && value.startsWith("/authorize?") && value.contains('\\').not()
    return if (allowed) value else "/account"
}
