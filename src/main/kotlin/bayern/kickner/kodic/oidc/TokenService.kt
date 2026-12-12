package bayern.kickner.kodic.oidc

import bayern.kickner.kodic.security.s256Challenge
import bayern.kickner.kodic.user.User
import bayern.kickner.kodic.user.UserRepository
import bayern.kickner.klogger.warnLog
import bayern.kickner.kodic.ResultOf2
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A PKCE verifier as RFC 7636 section 4.1 defines it. */
private val codeVerifierPattern = "[A-Za-z0-9._~-]{43,128}".toRegex()

/**
 * A parsed token request.
 *
 * @property clientSecret From Basic authentication or the form, `null` for public clients.
 */
data class TokenRequest(
    val grantType: String?,
    val code: String?,
    val redirectUri: String?,
    val codeVerifier: String?,
    val clientId: String?,
    val clientSecret: String?
)

/** A successful exchange: the JSON answer and whom it was for. */
data class TokenGrant(val body: JsonObject, val user: User, val clientId: String)

/** The token endpoint's logic: authorization code plus PKCE in, access token plus ID token out. */
class TokenService(
    private val clients: ClientRepository,
    private val codes: CodeRepository,
    private val accessTokens: AccessTokenRepository,
    private val idTokens: IdTokenFactory,
    private val users: UserRepository,
    private val onReplay: (clientId: String, userId: String) -> Unit = { _, _ -> }
) {

    /**
     * Exchanges a code. The code is used up as soon as it is presented, even when a later check fails: a code
     * never gets a second try. A replayed code also revokes the tokens issued with it.
     *
     * @return the JSON body of the success answer, or the error.
     */
    fun exchange(request: TokenRequest): ResultOf2<TokenGrant, OAuthError> {
        val client = when (val authenticated = clients.authenticate(request.clientId, request.clientSecret)) {
            is ResultOf2.Success -> authenticated.value
            is ResultOf2.Failure -> return ResultOf2.Failure(authenticated.value)
        }
        if (request.grantType != "authorization_code") return ResultOf2.Failure(OAuthError.unsupportedGrantType("Only authorization_code is supported"))
        val code = request.code ?: return ResultOf2.Failure(OAuthError.invalidRequest("code is missing"))
        val redirectUri = request.redirectUri ?: return ResultOf2.Failure(OAuthError.invalidRequest("redirect_uri is missing"))
        val verifier = request.codeVerifier
        if (verifier != null && verifier.matches(codeVerifierPattern).not()) return ResultOf2.Failure(OAuthError.invalidRequest("code_verifier is malformed"))

        val stored = when (val redemption = codes.redeem(code)) {
            is CodeRedemption.Valid -> redemption.code
            is CodeRedemption.Invalid -> return ResultOf2.Failure(OAuthError.invalidGrant("Unknown or expired code"))
            is CodeRedemption.Replayed -> {
                val revoked = accessTokens.revokeByCode(redemption.codeId)
                warnLog { "Authorization code replayed by client '${client.id}', revoked $revoked access token(s)" }
                onReplay(client.id, redemption.userId)
                return ResultOf2.Failure(OAuthError.invalidGrant("Code already used"))
            }
        }

        val matches = stored.clientId == client.id && stored.redirectUri == redirectUri
        if (matches.not()) return ResultOf2.Failure(OAuthError.invalidGrant("Code was issued for another client or redirect URI"))
        // With a challenge the verifier must match. Without one a verifier is a downgrade attempt (OAuth 2.1 section 4.1.3)
        val pkceValid = if (stored.codeChallenge == null) verifier == null else verifier != null && s256Challenge(verifier) == stored.codeChallenge
        if (pkceValid.not()) return ResultOf2.Failure(OAuthError.invalidGrant("PKCE verification failed"))

        val user = users.findById(stored.userId)?.takeIf { it.disabled.not() }
            ?: return ResultOf2.Failure(OAuthError.invalidGrant("User is no longer active"))

        val accessToken = accessTokens.issue(user.id, client.id, stored.scopes, stored.id)
        val idToken = idTokens.create(user, client.id, stored.scopes, stored.nonce, stored.authTime)
        val body = buildJsonObject {
            put("access_token", accessToken)
            put("token_type", "Bearer")
            put("expires_in", accessTokens.lifetime.inWholeSeconds)
            put("id_token", idToken)
            put("scope", stored.scopes.joinToString(" "))
        }
        return ResultOf2.Success(TokenGrant(body, user, client.id))
    }
}
