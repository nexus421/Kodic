package bayern.kickner.kodic.oidc

/**
 * An OAuth error as defined in RFC 6749 section 5.2 and OIDC Core 3.1.2.6.
 *
 * @property status HTTP status for token endpoint answers.
 */
data class OAuthError(val code: String, val description: String, val status: Int = 400) {
    /** Constructors for the error codes Kodic uses. */
    companion object {
        /** A parameter is missing, repeated or malformed. */
        fun invalidRequest(description: String) = OAuthError("invalid_request", description)
        /** Client authentication failed, answered with 401. */
        fun invalidClient(description: String) = OAuthError("invalid_client", description, 401)
        /** The code is unknown, expired, used or bound to another client or redirect URI. */
        fun invalidGrant(description: String) = OAuthError("invalid_grant", description)
        /** The token endpoint only knows `authorization_code`. */
        fun unsupportedGrantType(description: String) = OAuthError("unsupported_grant_type", description)
        /** The authorization endpoint only knows `code`. */
        fun unsupportedResponseType(description: String) = OAuthError("unsupported_response_type", description)
        /** The requested scopes are not allowed. */
        fun invalidScope(description: String) = OAuthError("invalid_scope", description)
        /** `prompt=none` without a usable session. */
        fun loginRequired(description: String) = OAuthError("login_required", description)
        /** The user may not use this app, for example because of its groups. */
        fun accessDenied(description: String) = OAuthError("access_denied", description)
        /** A `request` object was sent, Kodic does not take them. */
        fun requestNotSupported(description: String) = OAuthError("request_not_supported", description)
        /** A `request_uri` was sent, Kodic does not take them. */
        fun requestUriNotSupported(description: String) = OAuthError("request_uri_not_supported", description)
    }
}
