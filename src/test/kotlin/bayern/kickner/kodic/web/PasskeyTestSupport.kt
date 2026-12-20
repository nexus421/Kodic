package bayern.kickner.kodic.web

import bayern.kickner.kodic.passkey.CeremonyStart
import bayern.kickner.kodic.passkey.SoftPasskey
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.assertEquals

/** What a passkey login over HTTP leaves behind: the new session [cookie] and where `kodic.js` goes next. */
internal data class SignIn(val cookie: String, val redirect: String)

/** Sends [body] as `kodic.js` does: JSON from Kodic's own origin, with the session [cookie]. */
internal suspend fun HttpClient.postJson(services: Services, path: String, cookie: String?, body: String): HttpResponse = post(path) {
    header(HttpHeaders.Origin, services.config.origin)
    if (cookie != null) header(HttpHeaders.Cookie, "$SESSION_COOKIE=$cookie")
    contentType(ContentType.Application.Json)
    setBody(body)
}

/** Reads a ceremony start from [response], so a [SoftPasskey] can answer it. */
internal suspend fun ceremonyOf(response: HttpResponse): CeremonyStart {
    assertEquals(HttpStatusCode.OK, response.status)
    return CeremonyStart(jsonOf(response).getValue("ceremonyId").jsonPrimitive.content, response.bodyAsText())
}

/** Signs in with [passkey] over HTTP, in a browser that may still have the session [cookie]. */
internal suspend fun HttpClient.signIn(services: Services, passkey: SoftPasskey, returnPath: String, cookie: String? = null): SignIn {
    val start = ceremonyOf(postJson(services, "/login/start", cookie, "{}"))
    val finished = postJson(services, "/login/finish", cookie, """{"ceremonyId":"${start.ceremonyId}","return":${JsonPrimitive(returnPath)},"credential":${passkey.signIn(start)}}""")
    assertEquals(HttpStatusCode.OK, finished.status)
    val fresh = finished.headers[HttpHeaders.SetCookie]!!.substringAfter("$SESSION_COOKIE=").substringBefore(";")
    return SignIn(fresh, jsonOf(finished).getValue("redirect").jsonPrimitive.content)
}

/** Confirms with [passkey] in the session [cookie] (step-up). A success carries the one-time proof as `confirmation`. */
internal suspend fun HttpClient.confirm(services: Services, cookie: String, passkey: SoftPasskey): HttpResponse {
    val start = ceremonyOf(postJson(services, "/account/confirm/start", cookie, "{}"))
    return postJson(services, "/account/confirm/finish", cookie, """{"ceremonyId":"${start.ceremonyId}","credential":${passkey.signIn(start)}}""")
}
