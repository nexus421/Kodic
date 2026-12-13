package bayern.kickner.kodic.oidc

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The OpenID Provider Metadata (OIDC Discovery 1.0) for [issuer]. Lists only what Kodic really does. */
fun discoveryDocument(issuer: String): JsonObject = buildJsonObject {
    put("issuer", issuer)
    put("authorization_endpoint", "$issuer/authorize")
    put("token_endpoint", "$issuer/token")
    put("userinfo_endpoint", "$issuer/userinfo")
    put("jwks_uri", "$issuer/jwks")
    put("end_session_endpoint", "$issuer/logout")
    put("response_types_supported", strings("code"))
    put("response_modes_supported", strings("query"))
    put("grant_types_supported", strings("authorization_code"))
    put("subject_types_supported", strings("public"))
    put("id_token_signing_alg_values_supported", strings("RS256"))
    put("scopes_supported", strings(*SUPPORTED_SCOPES.toTypedArray()))
    put("claims_supported", strings(*(SUPPORTED_CLAIMS + listOf("auth_time", "acr", "amr")).toTypedArray()))
    put("acr_values_supported", strings(ACR_PASSKEY))
    put("token_endpoint_auth_methods_supported", strings("client_secret_basic", "client_secret_post", "none"))
    put("code_challenge_methods_supported", strings("S256"))
    put("prompt_values_supported", strings("none", "login"))
    put("authorization_response_iss_parameter_supported", true)
    put("request_parameter_supported", false)
    put("request_uri_parameter_supported", false)
    put("claims_parameter_supported", false)
}

private fun strings(vararg values: String) = JsonArray(values.map { JsonPrimitive(it) })
