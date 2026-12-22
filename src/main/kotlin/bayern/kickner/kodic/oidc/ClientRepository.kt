package bayern.kickner.kodic.oidc

import bayern.kickner.kodic.ResultOf2
import bayern.kickner.kodic.config.isLoopback
import bayern.kickner.kodic.db.AccessTokens
import bayern.kickner.kodic.db.AuthCodes
import bayern.kickner.kodic.db.ClientHints
import bayern.kickner.kodic.db.Clients
import bayern.kickner.kodic.security.constantTimeEquals
import bayern.kickner.kodic.security.sha256Hex
import bayern.kickner.kodic.user.MAX_GROUPS
import bayern.kickner.kodic.user.isValidGroup
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import java.net.URI
import java.security.SecureRandom

/** Longest app name, it has to fit on the sign-in page. */
const val MAX_CLIENT_NAME = 60

/** More redirect URIs per app are a sign of a misunderstanding. */
const val MAX_REDIRECT_URIS = 10

/** Length of a generated client secret: 48 letters and digits are 285 bit. */
private const val CLIENT_SECRET_LENGTH = 48

private const val SECRET_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"

/** Longest generated client ID. */
private const val MAX_CLIENT_ID = 40

/**
 * One OpenID Connect client, called "app" in the UI.
 *
 * @property id The `client_id`, derived from the name when the app is created and fixed afterwards.
 * @property name Shown on the sign-in page ("Sign in to Dirl") and in the admin area.
 * @property secretHash SHA-256 of the client secret. `null` makes the client public (PKCE only, e.g. a single page
 * or native app). The secret itself exists only in the answer to the admin who created it.
 * @property pkce Require PKCE (`S256`). Only a client with secret may switch it off, for apps that cannot do PKCE.
 * A challenge that such a client sends anyway is still checked.
 * @property alwaysPasskey A running session is not enough for this app, see [AuthorizationService.decide].
 * @property allowedGroups Empty: every user may sign in. Otherwise only members of at least one of these groups.
 * @property redirectUris Compared character by character, no wildcards.
 * @property postLogoutRedirectUris Allowed targets after RP-initiated logout.
 * @property lastSignInAt When Kodic last issued a code for this client, Unix milliseconds.
 */
data class Client(
    val id: String,
    val name: String,
    val secretHash: String?,
    val pkce: Boolean = true,
    val alwaysPasskey: Boolean = false,
    val allowedGroups: List<String> = emptyList(),
    val redirectUris: List<String>,
    val postLogoutRedirectUris: List<String> = emptyList(),
    val createdAt: Long = 0,
    val lastSignInAt: Long? = null
) {
    /** True for a client without secret. */
    val isPublic: Boolean get() = secretHash == null

    /** True when a user with [groups] may sign in to this client. */
    fun admits(groups: Set<String>): Boolean = allowedGroups.isEmpty() || allowedGroups.any { it in groups }
}

/**
 * What an admin sets on an app, for creating and for editing.
 *
 * @property allowedGroups Chosen from the known groups, never typed.
 */
data class ClientSettings(
    val name: String,
    val redirectUris: List<String>,
    val postLogoutRedirectUris: List<String> = emptyList(),
    val allowedGroups: Set<String> = emptySet(),
    val pkce: Boolean = true,
    val alwaysPasskey: Boolean = false
)

/**
 * A client together with its secret in clear text, right after it was created or renewed. The only moment the
 * secret exists outside the app, it is shown once and then gone.
 */
data class ClientWithSecret(val client: Client, val secret: String?)

/** Expected failures of app management, each with a message for the UI. */
sealed class ClientError(val message: String) {
    /** The name is blank or too long. */
    data object InvalidName : ClientError("Give the app a name of up to $MAX_CLIENT_NAME characters.")
    /** No redirect URI was entered. */
    data object NoRedirectUri : ClientError("Enter at least one redirect URI.")
    /** More redirect URIs than allowed. */
    data object TooManyRedirectUris : ClientError("An app can have at most $MAX_REDIRECT_URIS redirect URIs.")
    /** One redirect URI is not acceptable, [problem] says why. */
    class InvalidRedirectUri(uri: String, problem: String) : ClientError("The address '$uri' $problem.")
    /** A group name that is not valid, or too many. Whether the group exists is not checked. */
    data object InvalidGroup : ClientError("Choose at most $MAX_GROUPS of the existing groups.")
    /** A public client was saved without PKCE. */
    data object PkceRequired : ClientError("Apps without their own server always need PKCE.")
    /** A secret was asked for a public client. */
    data object NoSecret : ClientError("This app runs in the browser or on a phone and has no secret.")
    /** No app with this ID. */
    data object NotFound : ClientError("App not found.")
}

/**
 * The apps, stored in the database and managed on the admin page. Validation lives here, so no route can store an
 * app that the authorization endpoint would treat in an unexpected way.
 */
class ClientRepository(
    private val db: Database,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom()
) {

    /** All apps, sorted by name. */
    fun all(): List<Client> = transaction(db) { Clients.selectAll().map { it.toClient() } }.sortedBy { it.name.lowercase() }

    /** The app with [clientId], or `null`. */
    fun find(clientId: String?): Client? {
        if (clientId.isNullOrEmpty()) return null
        return transaction(db) { Clients.selectAll().where { Clients.id eq clientId }.singleOrNull()?.toClient() }
    }

    /**
     * Creates an app. With [confidential] Kodic generates a secret (285 bit) and returns it once, otherwise the app
     * is public and always needs PKCE. The client ID is derived from the name and made unique.
     */
    fun create(settings: ClientSettings, confidential: Boolean): ResultOf2<ClientWithSecret, ClientError> {
        val clean = settings.cleaned()
        problemOf(clean, confidential)?.let { return ResultOf2.Failure(it) }
        val secret = if (confidential) newClientSecret(random) else null
        val client = transaction(db) {
            val taken = Clients.selectAll().map { it[Clients.id] }.toSet()
            val client = Client(
                id = uniqueId(clean.name, taken),
                name = clean.name,
                secretHash = secret?.let(::sha256Hex),
                pkce = clean.pkce,
                alwaysPasskey = clean.alwaysPasskey,
                allowedGroups = clean.allowedGroups.sorted(),
                redirectUris = clean.redirectUris,
                postLogoutRedirectUris = clean.postLogoutRedirectUris,
                createdAt = clock()
            )
            insertRow(client)
            client
        }
        return ResultOf2.Success(ClientWithSecret(client, secret))
    }

    /** Replaces the settings of [clientId]. Whether the app has a secret does not change. */
    fun update(clientId: String, settings: ClientSettings): ResultOf2<Client, ClientError> {
        val existing = find(clientId) ?: return ResultOf2.Failure(ClientError.NotFound)
        val clean = settings.cleaned()
        problemOf(clean, existing.isPublic.not())?.let { return ResultOf2.Failure(it) }
        transaction(db) {
            Clients.update({ Clients.id eq clientId }) {
                it[name] = clean.name
                it[pkce] = clean.pkce
                it[alwaysPasskey] = clean.alwaysPasskey
                it[allowedGroups] = clean.allowedGroups.sorted().joinToString(" ")
                it[redirectUris] = clean.redirectUris.joinToString("\n")
                it[postLogoutRedirectUris] = clean.postLogoutRedirectUris.joinToString("\n")
            }
        }
        return ResultOf2.Success(find(clientId)!!)
    }

    /** Replaces the secret of [clientId] with a new one, the old one stops working at once. */
    fun renewSecret(clientId: String): ResultOf2<ClientWithSecret, ClientError> {
        val existing = find(clientId) ?: return ResultOf2.Failure(ClientError.NotFound)
        if (existing.isPublic) return ResultOf2.Failure(ClientError.NoSecret)
        val secret = newClientSecret(random)
        transaction(db) { Clients.update({ Clients.id eq clientId }) { it[secretHash] = sha256Hex(secret) } }
        return ResultOf2.Success(ClientWithSecret(existing.copy(secretHash = sha256Hex(secret)), secret))
    }

    /** Deletes [clientId] with its open codes, access tokens and hints. Returns the deleted app. */
    fun delete(clientId: String): ResultOf2<Client, ClientError> {
        val existing = find(clientId) ?: return ResultOf2.Failure(ClientError.NotFound)
        transaction(db) {
            AuthCodes.deleteWhere { AuthCodes.clientId eq clientId }
            AccessTokens.deleteWhere { AccessTokens.clientId eq clientId }
            ClientHints.deleteWhere { ClientHints.clientId eq clientId }
            Clients.deleteWhere { Clients.id eq clientId }
        }
        return ResultOf2.Success(existing)
    }

    /** Notes that a code was just issued for [clientId], for "last sign-in" on the admin page. */
    fun recordSignIn(clientId: String) {
        transaction(db) { Clients.update({ Clients.id eq clientId }) { it[lastSignInAt] = clock() } }
    }

    /**
     * Authenticates a client at the token endpoint. A confidential client must send its secret, a public client
     * must not send one (a secret where none is expected is a misconfiguration worth failing loudly on). The hash
     * of the sent secret is compared in constant time.
     */
    fun authenticate(clientId: String?, secret: String?): ResultOf2<Client, OAuthError> {
        val client = find(clientId) ?: return ResultOf2.Failure(OAuthError.invalidClient("Unknown client"))
        val expected = client.secretHash
        return when {
            expected == null && secret != null -> ResultOf2.Failure(OAuthError.invalidClient("Public client must not send a secret"))
            expected == null -> ResultOf2.Success(client)
            secret == null -> ResultOf2.Failure(OAuthError.invalidClient("Client authentication required"))
            constantTimeEquals(expected, sha256Hex(secret)).not() -> ResultOf2.Failure(OAuthError.invalidClient("Client authentication failed"))
            else -> ResultOf2.Success(client)
        }
    }

    /**
     * Stores [client] as it is, with a known secret. Only for tests and the development server, which need fixed
     * client IDs and secrets.
     */
    internal fun insert(client: Client) {
        transaction(db) { insertRow(client) }
    }

    private fun insertRow(client: Client) {
        Clients.insert {
            it[id] = client.id
            it[name] = client.name
            it[secretHash] = client.secretHash
            it[pkce] = client.pkce
            it[alwaysPasskey] = client.alwaysPasskey
            it[allowedGroups] = client.allowedGroups.joinToString(" ")
            it[redirectUris] = client.redirectUris.joinToString("\n")
            it[postLogoutRedirectUris] = client.postLogoutRedirectUris.joinToString("\n")
            it[createdAt] = client.createdAt
            it[lastSignInAt] = client.lastSignInAt
        }
    }

    private fun problemOf(settings: ClientSettings, confidential: Boolean): ClientError? {
        val uriProblem = (settings.redirectUris + settings.postLogoutRedirectUris)
            .firstNotNullOfOrNull { uri -> redirectUriProblem(uri)?.let { ClientError.InvalidRedirectUri(uri, it) } }
        return when {
            settings.name.isEmpty() || settings.name.length > MAX_CLIENT_NAME -> ClientError.InvalidName
            settings.redirectUris.isEmpty() -> ClientError.NoRedirectUri
            settings.redirectUris.size > MAX_REDIRECT_URIS || settings.postLogoutRedirectUris.size > MAX_REDIRECT_URIS -> ClientError.TooManyRedirectUris
            uriProblem != null -> uriProblem
            settings.allowedGroups.size > MAX_GROUPS || settings.allowedGroups.any { isValidGroup(it).not() } -> ClientError.InvalidGroup
            settings.pkce.not() && confidential.not() -> ClientError.PkceRequired
            else -> null
        }
    }

    private fun ClientSettings.cleaned() = ClientSettings(
        name = name.trim(),
        redirectUris = redirectUris.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
        postLogoutRedirectUris = postLogoutRedirectUris.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
        allowedGroups = allowedGroups.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet(),
        pkce = pkce,
        alwaysPasskey = alwaysPasskey
    )

    private fun ResultRow.toClient() = Client(
        id = this[Clients.id],
        name = this[Clients.name],
        secretHash = this[Clients.secretHash],
        pkce = this[Clients.pkce],
        alwaysPasskey = this[Clients.alwaysPasskey],
        allowedGroups = this[Clients.allowedGroups].split(' ').filter { it.isNotEmpty() },
        redirectUris = this[Clients.redirectUris].lines().filter { it.isNotEmpty() },
        postLogoutRedirectUris = this[Clients.postLogoutRedirectUris].lines().filter { it.isNotEmpty() },
        createdAt = this[Clients.createdAt],
        lastSignInAt = this[Clients.lastSignInAt]
    )
}

/**
 * A client secret of letters and digits only. No `-` or `_` as in Base64url: they get lost when someone copies the
 * secret by hand or double-clicks it, and some apps reject them.
 */
internal fun newClientSecret(random: SecureRandom): String =
    String(CharArray(CLIENT_SECRET_LENGTH) { SECRET_ALPHABET[random.nextInt(SECRET_ALPHABET.length)] })

/**
 * A client ID from [name]: lowercase letters and digits, everything else becomes a single `-`. "My Dirl" becomes
 * `my-dirl`, a second one `my-dirl-2`.
 */
internal fun uniqueId(name: String, taken: Set<String>): String {
    val base = name.lowercase().replace("[^a-z0-9]+".toRegex(), "-").trim('-').take(MAX_CLIENT_ID).trim('-').ifEmpty { "app" }
    if (base !in taken) return base
    return generateSequence(2) { it + 1 }.map { "$base-$it" }.first { it !in taken }
}

/** Schemes that are never a redirect target: the browser would run or read them instead of calling an app. */
private val forbiddenSchemes = setOf("javascript", "data", "vbscript", "file")

/**
 * Checks one redirect URI. https everywhere, http only for loopback (native apps and local development), any
 * other scheme is a custom scheme of a native app and allowed, except schemes a browser runs or reads locally
 * ([forbiddenSchemes]). Schemes are compared in lowercase. Fragments are forbidden by RFC 6749.
 *
 * @return what is wrong, phrased to follow "The address '...'", or `null` when the URI is fine.
 */
fun redirectUriProblem(value: String): String? {
    val uri = runCatching { URI(value) }.getOrNull() ?: return "is not a valid address"
    val scheme = uri.scheme?.lowercase() ?: return "must be a full address starting with https://"
    if (uri.rawFragment != null) return "must not contain a fragment (#)"
    if (scheme in forbiddenSchemes) return "must not use the $scheme scheme"
    if (scheme == "http" && isLoopback(uri.host ?: "").not()) return "must use https (http is only allowed for localhost)"
    if (scheme == "https" && uri.host.isNullOrEmpty()) return "has no host"
    return null
}
