package bayern.kickner.kodic.oidc

import bayern.kickner.kodic.ResultOf2
import bayern.kickner.klogger.infoLog
import bayern.kickner.klogger.warnLog
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.KeyUse
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days

/** RSA key size. 3072 bit is the current recommendation for keys used beyond 2030. */
private const val KEY_SIZE = 3072

/** A signing key is replaced after this time, so an old backup that contains it becomes worthless. */
val KEY_ROTATION_INTERVAL: Duration = 90.days

/** A new key appears in `/jwks` this long before it signs, so apps that cache the key set know it in time. */
val KEY_PREPUBLISH: Duration = 2.days

/** A replaced key stays in `/jwks` this long. ID tokens live an hour, the rest is room for slow caches. */
val KEY_RETIREMENT_GRACE: Duration = 1.days

private val json = Json { prettyPrint = true }

/** One key as stored in `signing-keys.json`. Times are Unix milliseconds. */
@Serializable
private data class StoredKey(val jwk: String, val createdAt: Long, val activeFrom: Long, val retiredAt: Long? = null)

@Serializable
private data class KeyFile(val keys: List<StoredKey>)

/** A key with its parsed JWK. */
private data class Entry(val key: RSAKey, val createdAt: Long, val activeFrom: Long, val retiredAt: Long?) {
    val kid: String get() = key.keyID
    fun stored() = StoredKey(key.toJSONString(), createdAt, activeFrom, retiredAt)
}

/** What a rotation step changed, for the audit log and the webhook. */
sealed interface KeyChange {
    val kid: String

    /** A new key was created. It signs from [activeFrom] on. */
    data class Created(override val kid: String, val activeFrom: Long) : KeyChange

    /** A replaced key left `/jwks`. */
    data class Removed(override val kid: String) : KeyChange
}

/**
 * The RSA keys that sign ID tokens, stored in one file (`0600`). Normally one key is active. Every
 * [KEY_ROTATION_INTERVAL] a new key is created [KEY_PREPUBLISH] ahead and published, then it takes over and the old
 * one stays in `/jwks` for [KEY_RETIREMENT_GRACE]. Which key signs is decided by time on every call, the
 * [rotateIfDue] step only creates and removes keys.
 *
 * The file can be changed by a second process (`rotate-key`), [reloadIfChanged] picks that up.
 *
 * @property createdOnStart True when this start created the first key, which the admin should hear about.
 */
class SigningKeys private constructor(
    private val file: Path,
    private val clock: () -> Long,
    initial: List<Entry>,
    val createdOnStart: Boolean
) {
    @Volatile
    private var entries: List<Entry> = initial

    @Volatile
    private var loadedModified: Long = modifiedTime(file)
    private var failedModified: Long? = null
    private var refusedModified: Long? = null

    /** The key that signs now: the newest whose time has come. */
    val active: RSAKey get() = activeEntry(clock(), entries).key

    /** Keys that apps may see tokens from: the active one, the next one and replaced ones within their grace. */
    val published: List<RSAKey> get() = publishedEntries(clock()).map { it.key }

    /** The public keys as JWK Set JSON for `/jwks`. */
    val publicJwkSetJson: String get() = JWKSet(published.map { it.toPublicJWK() }).toString(true)

    /** The published key with [kid], `null` for an unknown or removed one. */
    fun find(kid: String?): RSAKey? = published.firstOrNull { it.keyID == kid }

    /**
     * Creates the next key when the active one is due, marks replaced keys and removes keys whose grace is over.
     * Cheap when nothing is due. Changes nothing while the file holds a change of another process that this server
     * could not read, see [reloadIfChanged].
     */
    @Synchronized
    fun rotateIfDue(): List<KeyChange> {
        val now = clock()
        val changes = mutableListOf<KeyChange>()
        var updated = entries.sortedBy { it.activeFrom }

        val current = activeEntry(now, updated)
        val pending = updated.any { it.activeFrom > now }
        if (pending.not() && now >= current.activeFrom + (KEY_ROTATION_INTERVAL - KEY_PREPUBLISH).inWholeMilliseconds) {
            // A server that was down for a while catches up: the new key then waits the full pre-publish time
            val activeFrom = maxOf(current.activeFrom + KEY_ROTATION_INTERVAL.inWholeMilliseconds, now + KEY_PREPUBLISH.inWholeMilliseconds)
            val created = generate(now, activeFrom)
            updated = updated + created
            changes += KeyChange.Created(created.kid, activeFrom)
        }

        updated = markRetired(updated, now)
        val (expired, kept) = updated.partition { it.retiredAt != null && now >= it.retiredAt + KEY_RETIREMENT_GRACE.inWholeMilliseconds }
        expired.forEach { changes += KeyChange.Removed(it.kid) }

        if (kept != entries.sortedBy { it.activeFrom }) {
            // Another process (rotate-key) wrote a file this server could not read: never overwrite its keys
            if (changedOutside()) return emptyList()
            save(kept)
        }
        return changes
    }

    /** Replaces the active key at once, for a suspected leak. The old key stays published for the grace time. */
    @Synchronized
    fun rotateNow(): KeyChange.Created {
        val now = clock()
        val created = generate(now, now)
        // Pending keys of the normal schedule are dropped: the new key starts a fresh interval
        val retired = entries.filter { it.activeFrom <= now }.map { if (it.retiredAt == null) it.copy(retiredAt = now) else it }
        save(retired + created)
        return KeyChange.Created(created.kid, now)
    }

    /** Reads the file again when another process (`rotate-key`) changed it. */
    @Synchronized
    fun reloadIfChanged() {
        val modified = modifiedTime(file)
        if (modified == loadedModified) return
        when (val result = read(file)) {
            is ResultOf2.Success -> {
                loadedModified = modified
                entries = result.value
                infoLog { "Signing keys reloaded, ${result.value.size} key(s)" }
            }

            // Not remembered as loaded, so a fixed file (for example its owner) is picked up on the next run
            is ResultOf2.Failure -> if (modified != failedModified) {
                failedModified = modified
                warnLog { "Signing key file changed but cannot be read, still signing with the old key: ${result.value}" }
            }
        }
    }

    private fun publishedEntries(now: Long): List<Entry> =
        entries.filter { it.retiredAt == null || now < it.retiredAt + KEY_RETIREMENT_GRACE.inWholeMilliseconds }
            .sortedByDescending { it.activeFrom }

    /** True when the file exists and was changed since this server last loaded or saved it. Warns once per change. */
    private fun changedOutside(): Boolean {
        if (Files.exists(file).not()) return false
        val modified = modifiedTime(file)
        if (modified == loadedModified) return false
        if (modified != refusedModified) {
            refusedModified = modified
            warnLog { "Signing key file was changed by another process and cannot be read, scheduled rotation waits" }
        }
        return true
    }

    private fun save(newEntries: List<Entry>) {
        write(file, newEntries)
        entries = newEntries
        loadedModified = modifiedTime(file)
    }

    /** Opening and creating the key file. */
    companion object {
        /**
         * Loads the keys from [file], or creates the first key when neither [file] nor the single-key file of earlier
         * versions ([legacyFile], taken over as active key) exists. A file that exists but cannot be read is an
         * error, never a reason to create a new key: a silent new key would hide the real cause (wrong permissions,
         * a broken disk).
         */
        fun open(file: Path, legacyFile: Path? = null, clock: () -> Long = System::currentTimeMillis): ResultOf2<SigningKeys, String> {
            if (Files.exists(file)) {
                return when (val result = read(file)) {
                    is ResultOf2.Success -> ResultOf2.Success(SigningKeys(file, clock, result.value, createdOnStart = false))
                    is ResultOf2.Failure -> result
                }
            }
            return runCatching {
                val now = clock()
                val migrated = legacyFile?.takeIf { Files.exists(it) }?.let { legacy ->
                    val key = RSAKey.parse(Files.readString(legacy))
                    require(key.isPrivate) { "$legacy holds no private key" }
                    Entry(key, now, 0, null)
                }
                val first = migrated ?: generate(now, now)
                write(file, listOf(first))
                if (migrated != null) Files.delete(legacyFile)
                SigningKeys(file, clock, listOf(first), createdOnStart = migrated == null)
            }.fold(
                onSuccess = { ResultOf2.Success(it) },
                onFailure = { ResultOf2.Failure("Signing keys $file could not be created: ${it.message}") }
            )
        }

        private fun activeEntry(now: Long, from: List<Entry>): Entry =
            from.filter { it.activeFrom <= now }.maxByOrNull { it.activeFrom } ?: from.minBy { it.activeFrom }

        /** A key is retired once a newer key became active. */
        private fun markRetired(sorted: List<Entry>, now: Long): List<Entry> = sorted.mapIndexed { index, entry ->
            val successor = sorted.drop(index + 1).firstOrNull { it.activeFrom <= now }
            if (entry.retiredAt == null && successor != null) entry.copy(retiredAt = successor.activeFrom) else entry
        }

        private fun read(file: Path): ResultOf2<List<Entry>, String> = runCatching {
            val stored = json.decodeFromString(KeyFile.serializer(), Files.readString(file)).keys
            require(stored.isNotEmpty()) { "no key in the file" }
            stored.map { entry ->
                val key = RSAKey.parse(entry.jwk)
                require(key.isPrivate) { "key ${key.keyID} holds no private part" }
                Entry(key, entry.createdAt, entry.activeFrom, entry.retiredAt)
            }
        }.fold(
            onSuccess = { ResultOf2.Success(it) },
            // The JSON parser quotes the file after "JSON input", which would put private key material into the log
            onFailure = { ResultOf2.Failure("Signing keys $file could not be read: ${it.message?.substringBefore("JSON input")?.trim()}") }
        )

        private fun generate(now: Long, activeFrom: Long): Entry {
            val key = RSAKeyGenerator(KEY_SIZE)
                .keyUse(KeyUse.SIGNATURE)
                .algorithm(JWSAlgorithm.RS256)
                .keyID("kodic-$now")
                .generate()
            return Entry(key, now, activeFrom, null)
        }

        /** Written next to the target and moved, so a crash never leaves a half-written file behind. */
        private fun write(file: Path, entries: List<Entry>) {
            val directory = file.toAbsolutePath().parent
            Files.createDirectories(directory)
            val temporary = Files.createTempFile(directory, "signing-keys", ".tmp")
            restrictToOwner(temporary)
            Files.writeString(temporary, json.encodeToString(KeyFile.serializer(), KeyFile(entries.map { it.stored() })))
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }

        private fun modifiedTime(file: Path): Long = runCatching { Files.getLastModifiedTime(file).toMillis() }.getOrDefault(0L)
    }
}

/** Sets `rw-------` where the file system supports POSIX permissions. */
private fun restrictToOwner(file: Path) {
    try {
        Files.setPosixFilePermissions(file, setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE))
    } catch (_: UnsupportedOperationException) {
        // Not a POSIX file system (e.g. Windows): the directory permissions have to protect the key
    }
}
