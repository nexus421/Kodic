package bayern.kickner.kodic.oidc

import bayern.kickner.kodic.user.User
import com.nimbusds.jose.JOSEObjectType
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.crypto.RSASSAVerifier
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Date
import kotlin.time.Duration

/** Every user claim Kodic can put into an ID token or the UserInfo answer. */
val SUPPORTED_CLAIMS = listOf("sub", "preferred_username", "name", "email", "email_verified", "groups")

/**
 * `acr` of every ID token: phishing-resistant authentication ("phr" from the OpenID EAP ACR values). Every session
 * starts with a passkey ceremony, so every sign-in earns it. Not "phrh", synced passkeys are not hardware-bound.
 */
const val ACR_PASSKEY = "phr"

/**
 * `amr` of every ID token (RFC 8176): proof of possession of the passkey ("pop") together with user verification by
 * fingerprint, face or PIN, which Kodic requires ("mfa").
 */
val AMR_PASSKEY = listOf("pop", "mfa")

/**
 * The user claims for [scopes]. One function for ID token and UserInfo, so both always agree.
 *
 * `email_verified` is what the admin set for the user, `groups` a sorted list of the user's groups.
 */
fun claimsFor(user: User, scopes: Set<String>): Map<String, Any> = buildMap {
    put("sub", user.id)
    if ("profile" in scopes) {
        put("preferred_username", user.username)
        put("name", user.displayName)
    }
    if ("email" in scopes && user.email != null) {
        put("email", user.email)
        put("email_verified", user.emailVerified)
    }
    if ("groups" in scopes) put("groups", user.groups.sorted())
}

/** The claims as JSON object for `/userinfo`. Values are strings, booleans, numbers or lists of strings. */
fun Map<String, Any>.toJson(): JsonObject = JsonObject(
    mapValues { (_, value) ->
        when (value) {
            is Boolean -> JsonPrimitive(value)
            is Number -> JsonPrimitive(value)
            is Collection<*> -> JsonArray(value.map { JsonPrimitive(it.toString()) })
            else -> JsonPrimitive(value.toString())
        }
    }
)

/**
 * The `aud` of an ID token Kodic issued itself, used as `id_token_hint` at logout. The signature and issuer must
 * be Kodic's, expiry does not matter (the hint usually is an old token). `null` for anything else, also for a token
 * whose signing key was rotated out: an app that sends its `client_id` as well does not depend on it.
 */
fun audienceOfIdTokenHint(hint: String, keys: SigningKeys, issuer: String): String? = runCatching {
    val jwt = SignedJWT.parse(hint)
    val key = keys.find(jwt.header.keyID) ?: return@runCatching null
    val valid = jwt.verify(RSASSAVerifier(key.toRSAPublicKey())) && jwt.jwtClaimsSet.issuer == issuer
    if (valid) jwt.jwtClaimsSet.audience.singleOrNull() else null
}.getOrNull()

/** Creates signed ID tokens (RS256) for [issuer]. */
class IdTokenFactory(
    private val issuer: String,
    private val keys: SigningKeys,
    private val lifetime: Duration,
    private val clock: () -> Long = System::currentTimeMillis
) {

    /**
     * The serialized ID token for [user] and [clientId]. [authTime] is Unix milliseconds. `acr` and `amr` are always
     * [ACR_PASSKEY] and [AMR_PASSKEY], requested `acr_values` change nothing.
     */
    fun create(user: User, clientId: String, scopes: Set<String>, nonce: String?, authTime: Long): String {
        val now = clock()
        val claims = JWTClaimsSet.Builder()
            .issuer(issuer)
            .audience(clientId)
            .issueTime(Date(now))
            .expirationTime(Date(now + lifetime.inWholeMilliseconds))
            .claim("auth_time", authTime / 1000)
            .claim("acr", ACR_PASSKEY)
            .claim("amr", AMR_PASSKEY)
            .apply { if (nonce != null) claim("nonce", nonce) }
            .apply { claimsFor(user, scopes).forEach { (name, value) -> claim(name, value) } }
            .build()
        val key = keys.active
        val header = JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.keyID).type(JOSEObjectType.JWT).build()
        return SignedJWT(header, claims).apply { sign(RSASSASigner(key)) }.serialize()
    }
}
