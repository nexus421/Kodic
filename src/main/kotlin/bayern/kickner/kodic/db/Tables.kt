package bayern.kickner.kodic.db

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** Length of a UUID in text form. IDs are stored as text, readable with any SQLite tool. */
private const val ID_LENGTH = 36

/** Length of a SHA-256 hash in hex. */
private const val HASH_LENGTH = 64

/**
 * Accounts. Usernames are lowercase, an email is optional but unique when set. `email_verified` is set by an admin,
 * Kodic never sends mail. `groups` holds the group names separated by single spaces.
 */
object Users : Table("users") {
    val id = varchar("id", ID_LENGTH)
    val username = varchar("username", 32).uniqueIndex()
    val displayName = varchar("display_name", 100)
    val email = varchar("email", 254).nullable().uniqueIndex()
    val emailVerified = bool("email_verified").default(false)
    val groups = text("groups").default("")
    val isAdmin = bool("is_admin")
    val disabled = bool("disabled")
    val createdAt = long("created_at")
    override val primaryKey = PrimaryKey(id)
}

/** Registered passkeys. Binary values are stored as URL-safe Base64. */
object Passkeys : Table("passkeys") {
    val id = varchar("id", ID_LENGTH)
    val userId = varchar("user_id", ID_LENGTH).references(Users.id, onDelete = ReferenceOption.CASCADE).index()
    val credentialId = varchar("credential_id", 1400).uniqueIndex()
    val publicKeyCose = text("public_key_cose")
    val signatureCount = long("signature_count")
    val label = varchar("label", 64)
    val backupEligible = bool("backup_eligible")
    val backedUp = bool("backed_up")
    val transports = varchar("transports", 200)
    val createdAt = long("created_at")
    val lastUsedAt = long("last_used_at").nullable()
    override val primaryKey = PrimaryKey(id)
}

/**
 * Invite links. `NEW_USER` carries the future account's data, `ADD_PASSKEY` points to an existing user.
 * `is_setup` marks the one link for the first admin that is written to the log.
 */
object Invites : Table("invites") {
    val id = varchar("id", ID_LENGTH)
    val tokenHash = varchar("token_hash", HASH_LENGTH).uniqueIndex()
    val kind = varchar("kind", 16)
    val userId = varchar("user_id", ID_LENGTH).references(Users.id, onDelete = ReferenceOption.CASCADE).nullable()
    val username = varchar("username", 32).nullable()
    val displayName = varchar("display_name", 100).nullable()
    val email = varchar("email", 254).nullable()
    val emailVerified = bool("email_verified").default(false)
    val groups = text("groups").default("")
    val isAdmin = bool("is_admin")
    val isSetup = bool("is_setup")
    val createdAt = long("created_at")
    val expiresAt = long("expires_at")
    val usedAt = long("used_at").nullable()
    override val primaryKey = PrimaryKey(id)
}

/** Browser sessions at Kodic itself (not at the apps). */
object Sessions : Table("sessions") {
    val id = varchar("id", ID_LENGTH)
    val tokenHash = varchar("token_hash", HASH_LENGTH).uniqueIndex()
    val userId = varchar("user_id", ID_LENGTH).references(Users.id, onDelete = ReferenceOption.CASCADE).index()
    val authTime = long("auth_time")
    val expiresAt = long("expires_at")
    override val primaryKey = PrimaryKey(id)
}

/** Authorization codes, valid for 60 seconds and exactly one exchange. */
object AuthCodes : Table("auth_codes") {
    val id = varchar("id", ID_LENGTH)
    val codeHash = varchar("code_hash", HASH_LENGTH).uniqueIndex()
    val clientId = varchar("client_id", 64)
    val userId = varchar("user_id", ID_LENGTH).references(Users.id, onDelete = ReferenceOption.CASCADE)
    val redirectUri = text("redirect_uri")
    val scopes = varchar("scopes", 200)
    val nonce = text("nonce").nullable()
    val codeChallenge = varchar("code_challenge", 64).nullable()
    val authTime = long("auth_time")
    val expiresAt = long("expires_at")
    val usedAt = long("used_at").nullable()
    override val primaryKey = PrimaryKey(id)
}

/** Opaque access tokens for `/userinfo`. Stored so they can be revoked at once. */
object AccessTokens : Table("access_tokens") {
    val id = varchar("id", ID_LENGTH)
    val tokenHash = varchar("token_hash", HASH_LENGTH).uniqueIndex()
    val clientId = varchar("client_id", 64)
    val userId = varchar("user_id", ID_LENGTH).references(Users.id, onDelete = ReferenceOption.CASCADE).index()
    val scopes = varchar("scopes", 200)
    val codeId = varchar("code_id", ID_LENGTH).nullable().index()
    val expiresAt = long("expires_at")
    val revoked = bool("revoked")
    override val primaryKey = PrimaryKey(id)
}

/**
 * What Kodic noticed about a client. For now only whether it sent a PKCE challenge although `pkce` is off in the
 * config, so the admin page can suggest switching it on.
 */
object ClientHints : Table("client_hints") {
    val clientId = varchar("client_id", 64)
    val sentPkceAt = long("sent_pkce_at").nullable()
    override val primaryKey = PrimaryKey(clientId)
}

/** Every table, in creation order. */
val allTables = arrayOf(Users, Passkeys, Invites, Sessions, AuthCodes, AccessTokens, ClientHints)
