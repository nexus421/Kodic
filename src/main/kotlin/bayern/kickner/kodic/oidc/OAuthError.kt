package bayern.kickner.kodic.oidc

/**
 * An OAuth error as defined in RFC 6749 section 5.2 and OIDC Core 3.1.2.6.
 *
 * @property status HTTP status for token endpoint answers.
 */
data class OAuthError(val code: String, val description: String, val status: Int = 400) {
    /** Constructors for the error codes Kodic uses. */
    companion object {
        fun invalidRequest(description: String) = OAuthError("invalid_request", description)
        fun invalidClient(description: String) = OAuthError("invalid_client", description, 401)
        fun invalidGrant(description: String) = OAuthError("invalid_grant", description)
        fun unsupportedGrantType(description: String) = OAuthError("unsupported_grant_type", description)
        fun unsupportedResponseType(description: String) = OAuthError("unsupported_response_type", description)
        fun invalidScope(description: String) = OAuthError("invalid_scope", description)
        fun loginRequired(description: String) = OAuthError("login_required", description)
        fun accessDenied(description: String) = OAuthError("access_denied", description)
        fun requestNotSupported(description: String) = OAuthError("request_not_supported", description)
        fun requestUriNotSupported(description: String) = OAuthError("request_uri_not_supported", description)
    }
}
