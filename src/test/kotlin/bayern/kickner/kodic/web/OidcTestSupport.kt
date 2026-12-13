package bayern.kickner.kodic.web

import bayern.kickner.kodic.TEST_CHALLENGE
import bayern.kickner.kodic.TEST_SECRET
import bayern.kickner.kodic.TEST_VERIFIER
import bayern.kickner.kodic.confidentialClient
import bayern.kickner.kodic.oidc.Client
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.parameters
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64

/** Parameters of a valid authorization request of [client], with PKCE, `state` and `nonce`. */
internal fun authorizeParameters(client: Client = confidentialClient): Map<String, String> = linkedMapOf(
    "response_type" to "code",
    "client_id" to client.id,
    "redirect_uri" to client.redirectUris.first(),
    "scope" to "openid profile email",
    "state" to "s1",
    "nonce" to "n1",
    "code_challenge" to TEST_CHALLENGE,
    "code_challenge_method" to "S256"
)

/** The relative `/authorize` URL for [parameters]. */
internal fun authorizeUrl(parameters: Map<String, String>): String =
    "/authorize?" + parameters.entries.joinToString("&") { (name, value) -> "${encode(name)}=${encode(value)}" }

/** The decoded query of the `Location` header of [response]. */
internal fun redirectQuery(response: HttpResponse): Map<String, String> =
    URI(response.headers[HttpHeaders.Location]!!).rawQuery.orEmpty().split("&").filter { it.contains("=") }
        .associate { URLDecoder.decode(it.substringBefore("="), Charsets.UTF_8) to URLDecoder.decode(it.substringAfter("="), Charsets.UTF_8) }

/** Sends the authorization request [parameters] with the session [cookie]. */
internal suspend fun HttpClient.authorize(cookie: String, parameters: Map<String, String> = authorizeParameters()): HttpResponse =
    get(authorizeUrl(parameters)) { header(HttpHeaders.Cookie, "$SESSION_COOKIE=$cookie") }

/** Runs `/authorize` with the session [cookie] and returns the issued code. */
internal suspend fun HttpClient.codeFor(cookie: String, parameters: Map<String, String> = authorizeParameters()): String =
    redirectQuery(authorize(cookie, parameters)).getValue("code")

/** `Authorization: Basic` for [clientId] and [secret], both form-encoded first as RFC 6749 section 2.3.1 asks. */
internal fun basicHeader(clientId: String, secret: String = TEST_SECRET): String =
    "Basic " + Base64.getEncoder().encodeToString("${encode(clientId)}:${encode(secret)}".toByteArray())

/**
 * Posts [form] to `/token`. By default it is a valid exchange of [code] for [confidentialClient] with
 * `client_secret_post`. Pairs with a `null` value are left out.
 */
internal suspend fun HttpClient.token(
    code: String?,
    form: Map<String, String?> = mapOf(),
    authorization: String? = null
): HttpResponse {
    val defaults = mapOf(
        "grant_type" to "authorization_code",
        "code" to code,
        "redirect_uri" to confidentialClient.redirectUris.single(),
        "code_verifier" to TEST_VERIFIER,
        "client_id" to confidentialClient.id,
        "client_secret" to TEST_SECRET
    )
    val merged = defaults + form
    return submitForm(
        url = "/token",
        formParameters = parameters { merged.forEach { (name, value) -> if (value != null) append(name, value) } }
    ) { if (authorization != null) header(HttpHeaders.Authorization, authorization) }
}

/** The JSON body of [response]. */
internal suspend fun jsonOf(response: HttpResponse): JsonObject = Json.parseToJsonElement(response.bodyAsText()).jsonObject

private fun encode(value: String) = URLEncoder.encode(value, Charsets.UTF_8)
