package bayern.kickner.kodic.audit

import bayern.kickner.klogger.errorLog
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days

/** How long audit entries are kept. */
val AUDIT_RETENTION: Duration = 90.days

/** Entries per page on the activity page. */
const val AUDIT_PAGE_SIZE = 25

private val fileMonth: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM")
private val filePattern = "audit-(\\d{4}-\\d{2})\\.jsonl".toRegex()
private val json = Json { ignoreUnknownKeys = true }

/** Groups of actions, for the filter and the colour on the activity page. */
enum class AuditCategory(val label: String) {
    SIGN_IN("Sign-ins"),
    PASSKEY("Passkeys"),
    ADMIN("Administration"),
    KEY("Signing keys"),
    PROBLEM("Problems")
}

/**
 * Everything that ends up in the audit log. Only what matters: sign-ins, passkeys, admin actions, key changes and
 * problems. Never a token, code, link or secret.
 */
enum class AuditAction(val category: AuditCategory, val text: String) {
    LOGIN(AuditCategory.SIGN_IN, "Signed in with a passkey"),
    APP_SIGN_IN(AuditCategory.SIGN_IN, "Signed in to an app"),
    LOGOUT(AuditCategory.SIGN_IN, "Signed out"),
    LOGIN_FAILED(AuditCategory.PROBLEM, "Failed sign-ins"),
    ACCESS_DENIED_GROUP(AuditCategory.PROBLEM, "Access denied, not in an allowed group"),
    CODE_REPLAYED(AuditCategory.PROBLEM, "Authorization code used twice, tokens revoked"),
    PASSKEY_ADDED(AuditCategory.PASSKEY, "Passkey added"),
    PASSKEY_REMOVED(AuditCategory.PASSKEY, "Passkey removed"),
    PASSKEY_RENAMED(AuditCategory.PASSKEY, "Passkey renamed"),
    USER_INVITED(AuditCategory.ADMIN, "Invite created"),
    INVITE_REVOKED(AuditCategory.ADMIN, "Invite revoked"),
    USER_CREATED(AuditCategory.ADMIN, "Account created"),
    USER_UPDATED(AuditCategory.ADMIN, "Account changed"),
    USER_DISABLED(AuditCategory.ADMIN, "Account disabled"),
    USER_ENABLED(AuditCategory.ADMIN, "Account enabled"),
    USER_DELETED(AuditCategory.ADMIN, "Account deleted"),
    ADMIN_GRANTED(AuditCategory.ADMIN, "Admin role granted"),
    ADMIN_REVOKED(AuditCategory.ADMIN, "Admin role removed"),
    PASSKEY_LINK_CREATED(AuditCategory.ADMIN, "Passkey link created"),
    APP_CREATED(AuditCategory.ADMIN, "App added"),
    APP_UPDATED(AuditCategory.ADMIN, "App changed"),
    APP_SECRET_RENEWED(AuditCategory.ADMIN, "App secret renewed"),
    APP_DELETED(AuditCategory.ADMIN, "App deleted"),
    RECOVERY_LINK_CREATED(AuditCategory.ADMIN, "Recovery link created on the command line"),
    ADMIN_SETUP_LINK_CREATED(AuditCategory.ADMIN, "Setup link for the first admin created"),
    KEY_CREATED(AuditCategory.KEY, "Signing key created"),
    KEY_REMOVED(AuditCategory.KEY, "Old signing key removed")
}

/**
 * One line of an audit file.
 *
 * @property time ISO-8601 instant in UTC.
 * @property actor Username of who did it, `null` for Kodic itself.
 * @property target Username the action was about, if any.
 * @property app Name of the client, if any.
 * @property ip Client address, if the action came over HTTP.
 * @property detail Short free text. Never a secret.
 */
@Serializable
data class AuditEntry(
    val time: String,
    val action: AuditAction,
    val actor: String? = null,
    val target: String? = null,
    val app: String? = null,
    val ip: String? = null,
    val detail: String? = null
) {
    /** [time] as Unix milliseconds. */
    val millis: Long get() = Instant.parse(time).toEpochMilli()
}

/**
 * What the activity page asks for. `null` fields do not filter.
 *
 * @property user Matches [AuditEntry.actor] or [AuditEntry.target].
 * @property since Unix milliseconds.
 */
data class AuditFilter(
    val user: String? = null,
    val category: AuditCategory? = null,
    val app: String? = null,
    val since: Long? = null
) {
    /** True when [entry] passes every set field. */
    fun matches(entry: AuditEntry): Boolean =
        (user == null || entry.actor == user || entry.target == user) &&
            (category == null || entry.action.category == category) &&
            (app == null || entry.app == app) &&
            (since == null || entry.millis >= since)
}

/** One page of entries, newest first. */
data class AuditPage(val entries: List<AuditEntry>, val total: Int, val page: Int, val pageSize: Int) {
    /** True when an older page exists. */
    val hasOlder: Boolean get() = (page + 1) * pageSize < total
}

/**
 * The audit log: one JSON line per event, one file per month (`audit-2026-12.jsonl`) in [directory]. Writing goes
 * through one lock, a failure to write is logged and never stops the action that caused it. Files older than
 * [retention] are removed by [prune].
 */
class AuditLog(
    private val directory: Path,
    private val clock: () -> Long = System::currentTimeMillis,
    private val retention: Duration = AUDIT_RETENTION
) {

    /** Appends one entry. */
    @Synchronized
    fun record(
        action: AuditAction,
        actor: String? = null,
        target: String? = null,
        app: String? = null,
        ip: String? = null,
        detail: String? = null
    ) {
        val now = Instant.ofEpochMilli(clock())
        val entry = AuditEntry(now.toString(), action, actor, target, app, ip, detail?.take(300))
        runCatching {
            Files.createDirectories(directory)
            val file = directory.resolve("audit-${fileMonth.format(now.atZone(ZoneOffset.UTC))}.jsonl")
            // toByteArray replaces a broken surrogate (half an emoji) with "?", writeString would throw and lose the entry
            val line = json.encodeToString(AuditEntry.serializer(), entry) + "\n"
            Files.write(file, line.toByteArray(Charsets.UTF_8), StandardOpenOption.CREATE, StandardOpenOption.APPEND)
        }.onFailure { errorLog("Audit entry ${action.name} could not be written", it) }
    }

    /** The entries that pass [filter], newest first, cut into pages of [pageSize]. */
    fun query(filter: AuditFilter = AuditFilter(), page: Int = 0, pageSize: Int = AUDIT_PAGE_SIZE): AuditPage {
        val matching = readAll().filter(filter::matches)
        // A page past the end is capped, so page * pageSize cannot overflow
        val safePage = page.coerceIn(0, matching.size / pageSize)
        val entries = matching.drop(safePage * pageSize).take(pageSize)
        return AuditPage(entries, matching.size, safePage, pageSize)
    }

    /** Deletes files whose whole month is older than the retention. Returns the number of deleted files. */
    @Synchronized
    fun prune(): Int {
        val cutoff = Instant.ofEpochMilli(clock() - retention.inWholeMilliseconds)
        return files().count { (month, file) ->
            val monthEnd = month.plusMonths(1).atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC)
            monthEnd.isBefore(cutoff) && runCatching { Files.delete(file) }.isSuccess
        }
    }

    /** Every readable entry within the retention, newest first. Broken lines are skipped. */
    private fun readAll(): List<AuditEntry> {
        val cutoff = clock() - retention.inWholeMilliseconds
        return files().sortedByDescending { it.first }.flatMap { (_, file) ->
            runCatching { Files.readAllLines(file) }.getOrDefault(emptyList())
                .mapNotNull { line -> runCatching { json.decodeFromString(AuditEntry.serializer(), line) }.getOrNull() }
                .asReversed()
        }.filter { it.millis >= cutoff }
    }

    private fun files(): List<Pair<YearMonth, Path>> {
        if (Files.isDirectory(directory).not()) return emptyList()
        return directory.listDirectoryEntries("audit-*.jsonl").mapNotNull { file ->
            filePattern.matchEntire(file.name)?.let { YearMonth.parse(it.groupValues[1], fileMonth) to file }
        }
    }
}
