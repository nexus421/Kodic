package bayern.kickner.kodic

import bayern.kickner.kodic.audit.AuditAction
import bayern.kickner.kodic.audit.AuditLog
import bayern.kickner.kodic.config.AppConfig
import bayern.kickner.kodic.config.configSource
import bayern.kickner.kodic.config.isLoopback
import bayern.kickner.kodic.config.loadConfig
import bayern.kickner.kodic.db.openDatabase
import bayern.kickner.kodic.maintenance.CleanupJob
import bayern.kickner.kodic.maintenance.KeyRotationJob
import bayern.kickner.kodic.notify.FailedLoginAggregator
import bayern.kickner.kodic.notify.KodicEvent
import bayern.kickner.kodic.notify.WebhookNotifier
import bayern.kickner.kodic.notify.formatTimestamp
import bayern.kickner.kodic.notify.webhookDefaults
import bayern.kickner.kodic.oidc.AccessTokenRepository
import bayern.kickner.kodic.oidc.AuthorizationService
import bayern.kickner.kodic.oidc.ClientHintRepository
import bayern.kickner.kodic.oidc.ClientRepository
import bayern.kickner.kodic.oidc.CodeRepository
import bayern.kickner.kodic.oidc.IdTokenFactory
import bayern.kickner.kodic.oidc.KeyChange
import bayern.kickner.kodic.oidc.SigningKeys
import bayern.kickner.kodic.oidc.TokenService
import bayern.kickner.kodic.passkey.KodicCredentialRepository
import bayern.kickner.kodic.passkey.PasskeyRepository
import bayern.kickner.kodic.passkey.PasskeyService
import bayern.kickner.kodic.passkey.createRelyingParty
import bayern.kickner.kodic.session.SessionService
import bayern.kickner.kodic.user.InviteService
import bayern.kickner.kodic.user.User
import bayern.kickner.kodic.user.UserRepository
import bayern.kickner.kodic.web.RateLimiter
import bayern.kickner.kodic.web.Services
import bayern.kickner.kodic.web.kodic
import bayern.kickner.klogger.KLogger
import bayern.kickner.klogger.slf4j.slf4jBridge
import bayern.kickner.klogger.staticLog
import io.ktor.client.HttpClient
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.exposed.v1.jdbc.Database
import java.nio.file.Path
import java.security.SecureRandom
import java.time.ZoneId
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.minutes
import io.ktor.client.engine.cio.CIO as ClientCIO

private const val TAG = "Main"

/** `EX_USAGE` from sysexits.h: an unknown command line argument. */
private const val EXIT_USAGE = 64

/** `EX_CONFIG` from sysexits.h: config, database, signing key or command target rejected. A restart cannot fix it. */
private const val EXIT_CONFIG_ERROR = 78

/** The server could not start (e.g. the port is taken). */
private const val EXIT_START_FAILED = 1

private const val USAGE = "Usage: java -jar kodic.jar [config=<path> | config=-] [check | recover=<username> | rotate-key]"

/**
 * Version and build time for the log banner and the footer of the signed-in pages, e.g.
 * `0.1.0 (built 11.12.2026 10:30:00 CET)`. The build time is shown in [zone], by default the host's.
 */
internal fun appVersion(zone: ZoneId = ZoneId.systemDefault()): String = "${BuildConfig.VERSION} (built ${formatTimestamp(BuildConfig.BUILD_TIME, zone)})"

/** Scope for background work: webhooks and the maintenance jobs. */
val backgroundScope = CoroutineScope(Dispatchers.Default + SupervisorJob() + CoroutineName("background"))

/** What a start of Kodic does. */
sealed interface Command {
    /** Run the server. */
    data object Serve : Command

    /** Only validate the config. */
    data object Check : Command

    /** Write a "add a passkey" link for [username] to the log, for an admin who is locked out. */
    data class Recover(val username: String) : Command

    /** Replace the active signing key at once. */
    data object RotateKey : Command
}

/** The parsed command line. */
data class Arguments(val configPath: String, val command: Command)

/**
 * Entry point. Loads the config (`config=<path>`, default `config.json`, `config=-` reads standard input), opens database and signing keys and runs
 * the [Command] from the arguments.
 */
fun main(args: Array<String>) {
    KLogger.configure {
        logToConsole()
        minLevel = KLogger.Level.INFO
        // Ktor logs through SLF4J, only its warnings and errors are worth the journal
        slf4jBridge { minLevel = KLogger.Level.WARN }
    }

    val arguments = when (val parsed = parseArguments(args)) {
        is ResultOf2.Success -> parsed.value
        is ResultOf2.Failure -> fail(EXIT_USAGE, "${parsed.value} $USAGE")
    }
    val config = when (val result = loadConfig(arguments.configPath)) {
        is ResultOf2.Success -> result.value
        is ResultOf2.Failure -> fail(EXIT_CONFIG_ERROR, result.value)
    }
    if (arguments.command == Command.Check) {
        staticLog(KLogger.Level.INFO, TAG) { "Config ${configSource(arguments.configPath)} is valid" }
        return
    }

    val dataDir = Path.of(config.dataDir)
    val db = runCatching { openDatabase(dataDir.resolve("kodic.db")) }.getOrElse {
        fail(EXIT_CONFIG_ERROR, "Database could not be opened: ${it.message}")
    }
    val keys = when (val result = SigningKeys.open(dataDir.resolve("signing-keys.json"), legacyFile = dataDir.resolve("signing-key.json"))) {
        is ResultOf2.Success -> result.value
        is ResultOf2.Failure -> fail(EXIT_CONFIG_ERROR, result.value)
    }
    val audit = AuditLog(dataDir.resolve("audit"))
    val services = createServices(config, db, keys, audit)

    when (val command = arguments.command) {
        is Command.Recover -> recover(services, command.username)
        Command.RotateKey -> rotateKey(services)
        Command.Check, Command.Serve -> serve(services)
    }
}

/** Parses `config=<path>` and at most one command. */
internal fun parseArguments(args: Array<String>): ResultOf2<Arguments, String> {
    val commands = mutableListOf<Command>()
    val unknown = mutableListOf<String>()
    for (argument in args) {
        when {
            argument.startsWith("config=") -> Unit
            argument == "check" -> commands += Command.Check
            argument == "rotate-key" -> commands += Command.RotateKey
            argument.startsWith("recover=") && argument.length > "recover=".length -> commands += Command.Recover(argument.substringAfter("=").trim().lowercase())
            else -> unknown += argument
        }
    }
    if (unknown.isNotEmpty()) return ResultOf2.Failure("Unknown argument(s): ${unknown.joinToString(" ")}.")
    if (commands.size > 1) return ResultOf2.Failure("Only one command at a time.")
    return ResultOf2.Success(Arguments(configPathOf(args), commands.singleOrNull() ?: Command.Serve))
}

/** The value of the last `config=<path>` argument (`-` for standard input), `config.json` when there is none or it is empty. */
internal fun configPathOf(args: Array<String>): String =
    args.lastOrNull { it.startsWith("config=") }?.substringAfter("=")?.ifEmpty { null } ?: "config.json"

private fun serve(services: Services) {
    val config = services.config
    announceStart(services)
    CleanupJob(services.db, services.failedLogins, services.audit).start(backgroundScope)
    KeyRotationJob(services.keys, onChange = { reportKeyChange(services, it) }).start(backgroundScope)

    val server = embeddedServer(CIO, host = config.host, port = config.port) { kodic(services) }
    runCatching { server.start(wait = true) }.onFailure {
        fail(EXIT_START_FAILED, "Could not start on ${config.host}:${config.port}: ${it.message}")
    }
}

/**
 * `recover=<username>`: writes a one-time "add a passkey" link to the log. Whoever runs this has shell access and
 * could read database and keys anyway, so this opens no new door.
 */
private fun recover(services: Services, username: String) {
    val link = when (val result = createRecoveryLink(services, username)) {
        is ResultOf2.Success -> result.value
        is ResultOf2.Failure -> fail(EXIT_CONFIG_ERROR, result.value)
    }
    staticLog(KLogger.Level.WARN, TAG) { "Passkey link for '${link.user.username}', valid ${services.config.inviteLifetimeHours} h and once: ${link.url}" }
    if (link.user.disabled) staticLog(KLogger.Level.WARN, TAG) { "'${link.user.username}' is disabled. Enable the account before signing in." }
    waitFor(link.webhook)
}

/** A recovery link and whom it is for. [webhook] is the running notification, if any. */
class RecoveryLink(val user: User, val url: String, val webhook: Job?)

/** Creates the "add a passkey" link of `recover=<username>` with audit entry and webhook. */
internal fun createRecoveryLink(services: Services, username: String): ResultOf2<RecoveryLink, String> {
    val user = services.users.findByUsername(username) ?: return ResultOf2.Failure("There is no user '$username'.")
    val invite = services.invites.createAddPasskeyInvite(user)
    services.audit.record(AuditAction.RECOVERY_LINK_CREATED, target = user.username, detail = "command line")
    val webhook = services.notifier.send(KodicEvent.RecoveryLinkCreated(user.username))
    return ResultOf2.Success(RecoveryLink(user, services.config.issuer + invite.path, webhook))
}

/** `rotate-key`: a new signing key at once. A running server picks it up within a minute. */
private fun rotateKey(services: Services) {
    val change = services.keys.rotateNow()
    services.audit.record(AuditAction.KEY_CREATED, detail = "${change.kid}, replaced at once on the command line")
    staticLog(KLogger.Level.INFO, TAG) {
        "New signing key ${change.kid} is active. The old key stays in /jwks for a day. A running Kodic picks it up within a minute."
    }
    waitFor(services.notifier.send(KodicEvent.SigningKeyRotated(change.kid, change.activeFrom)))
}

/** Waits a bounded time for a webhook of a command line run, so the process does not end before it is sent. */
private fun waitFor(job: Job?) {
    if (job == null) return
    runBlocking { withTimeoutOrNull(1.minutes) { job.join() } }
}

/** Audit entry and webhook for a key change of the rotation job. */
private fun reportKeyChange(services: Services, change: KeyChange) {
    when (change) {
        is KeyChange.Created -> {
            services.audit.record(AuditAction.KEY_CREATED, detail = "${change.kid}, signs from ${formatTimestamp(change.activeFrom)}")
            services.notifier.send(KodicEvent.SigningKeyRotated(change.kid, change.activeFrom))
        }

        is KeyChange.Removed -> services.audit.record(AuditAction.KEY_REMOVED, detail = change.kid)
    }
}

/** Wires every service. The one [clock] and [random] go to every service explicitly. */
fun createServices(
    config: AppConfig,
    db: Database,
    keys: SigningKeys,
    audit: AuditLog,
    clock: () -> Long = System::currentTimeMillis,
    random: SecureRandom = SecureRandom(),
    httpClient: HttpClient = HttpClient(ClientCIO) { webhookDefaults() }
): Services {
    val users = UserRepository(db, clock)
    val passkeys = PasskeyRepository(db, clock)
    val invites = InviteService(db, users, passkeys, config.inviteLifetime, clock, random)
    val relyingParty = createRelyingParty(config, KodicCredentialRepository(db))
    val passkeyService = PasskeyService(relyingParty, passkeys, users)
    val sessions = SessionService(db, config.sessionLifetime, clock, random)
    val clients = ClientRepository(db, clock, random)
    val hints = ClientHintRepository(db, clock)
    val codes = CodeRepository(db, clock = clock, random = random)
    val accessTokens = AccessTokenRepository(db, config.accessTokenLifetime, clock, random)
    val idTokens = IdTokenFactory(config.issuer, keys, config.idTokenLifetime, clock)
    val notifier = WebhookNotifier(config.webhook, httpClient, backgroundScope, clock = clock)
    val failedLoginWindow = config.webhook?.failedLoginWindow ?: 15.minutes
    val onReplay = { clientId: String, userId: String ->
        audit.record(AuditAction.CODE_REPLAYED, target = users.findById(userId)?.username, app = clients.find(clientId)?.name ?: clientId)
    }

    return Services(
        config = config,
        db = db,
        users = users,
        invites = invites,
        passkeys = passkeys,
        passkeyService = passkeyService,
        sessions = sessions,
        clients = clients,
        clientHints = hints,
        authorization = AuthorizationService(config.issuer, clients, codes, hints, clock),
        tokens = TokenService(clients, codes, accessTokens, idTokens, users, onReplay),
        accessTokens = accessTokens,
        keys = keys,
        audit = audit,
        notifier = notifier,
        failedLogins = FailedLoginAggregator(notifier, audit, failedLoginWindow, clock),
        rateLimiter = RateLimiter(config.rateLimitPerMinute, clock),
        clock = clock
    )
}

/** Logs the banner and warnings, sends startup events and writes the setup link when there is no user. */
private fun announceStart(services: Services) {
    val config = services.config
    staticLog(KLogger.Level.INFO, TAG) {
        "Kodic ${appVersion()} on ${config.host}:${config.port} for ${config.issuer} (passkey RP ID '${config.rpId}') with ${services.clients.all().size} app(s)"
    }
    if (isLoopback(config.host).not()) {
        staticLog(KLogger.Level.WARN, TAG) {
            "Kodic listens on ${config.host}. Anyone reaching it directly can fake X-Forwarded-For, make the port reachable for the proxy only."
        }
    }
    if (services.keys.createdOnStart) {
        services.audit.record(AuditAction.KEY_CREATED, detail = "${services.keys.active.keyID}, first key")
        services.notifier.send(KodicEvent.SigningKeyCreated())
    }

    val setup = services.invites.createAdminSetupInviteIfNoUsers() ?: return
    // The one link that is deliberately logged: without users there is no other way in
    staticLog(KLogger.Level.WARN, TAG) {
        "No users yet. Create the first admin within ${config.inviteLifetimeHours} h: ${config.issuer}${setup.path}"
    }
    services.audit.record(AuditAction.ADMIN_SETUP_LINK_CREATED)
    services.notifier.send(KodicEvent.AdminSetupLinkCreated())
}

/** Logs [message] as error and ends the process with [code]. */
private fun fail(code: Int, message: String): Nothing {
    staticLog(KLogger.Level.ERROR, TAG) { message }
    exitProcess(code)
}
