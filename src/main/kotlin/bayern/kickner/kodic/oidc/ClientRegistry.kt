package bayern.kickner.kodic.oidc

import bayern.kickner.kodic.config.ClientConfig
import bayern.kickner.kodic.security.constantTimeEquals
import bayern.kickner.kodic.ResultOf2

/** The clients from the config, looked up by `client_id`. */
class ClientRegistry(clients: List<ClientConfig>) {
    private val byId = clients.associateBy { it.id }

    /** All clients, for the admin page. */
    val all: List<ClientConfig> = clients.sortedBy { it.name }

    /** The client with [clientId], or `null`. */
    fun find(clientId: String?): ClientConfig? = clientId?.let { byId[it] }

    /**
     * Authenticates a client at the token endpoint. A confidential client must send its secret, a public client
     * must not send one (a secret where none is expected is a misconfiguration worth failing loudly on).
     */
    fun authenticate(clientId: String?, secret: String?): ResultOf2<ClientConfig, OAuthError> {
        val client = find(clientId) ?: return ResultOf2.Failure(OAuthError.invalidClient("Unknown client"))
        val expected = client.secret
        return when {
            expected == null && secret != null -> ResultOf2.Failure(OAuthError.invalidClient("Public client must not send a secret"))
            expected == null -> ResultOf2.Success(client)
            secret == null -> ResultOf2.Failure(OAuthError.invalidClient("Client authentication required"))
            constantTimeEquals(expected, secret).not() -> ResultOf2.Failure(OAuthError.invalidClient("Client authentication failed"))
            else -> ResultOf2.Success(client)
        }
    }
}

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
