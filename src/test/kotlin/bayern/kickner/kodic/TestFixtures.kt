package bayern.kickner.kodic

import bayern.kickner.kodic.audit.AuditLog
import bayern.kickner.kodic.config.AppConfig
import bayern.kickner.kodic.db.openDatabase
import bayern.kickner.kodic.oidc.Client
import bayern.kickner.kodic.oidc.ClientRepository
import bayern.kickner.kodic.oidc.SigningKeys
import bayern.kickner.kodic.security.sha256Hex
import bayern.kickner.kodic.passkey.VerifiedRegistration
import bayern.kickner.kodic.user.Profile
import bayern.kickner.kodic.user.User
import bayern.kickner.kodic.user.UserRepository
import bayern.kickner.kodic.web.Services
import org.jetbrains.exposed.v1.jdbc.Database
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.time.Duration

/** A clock that only moves when told to. */
class TestClock(var now: Long = 1_800_000_000_000L) {
    /** The function form every service takes. */
    val function: () -> Long = { now }

    /** Moves the clock forward. */
    fun advance(duration: Duration) {
        now += duration.inWholeMilliseconds
    }
}

/** PKCE example from RFC 7636 appendix B. */
const val TEST_VERIFIER = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"

/** `S256` of [TEST_VERIFIER]. */
const val TEST_CHALLENGE = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"

const val TEST_SECRET = "0123456789abcdef0123456789abcdef-secret"

val confidentialClient = Client("app", "App", sha256Hex(TEST_SECRET), redirectUris = listOf("https://app.example.com/callback"))
val publicClient = Client("native", "Native", null, redirectUris = listOf("http://127.0.0.1:9000/callback"))

/** A confidential client without PKCE requirement, for apps that cannot do PKCE. */
val legacyClient = Client("legacy", "Legacy", sha256Hex(TEST_SECRET), pkce = false, redirectUris = listOf("https://legacy.example.com/callback"))

/** A client only the group `family` may use. */
val familyClient = Client("photos", "Photos", sha256Hex(TEST_SECRET), allowedGroups = listOf("family"), redirectUris = listOf("https://photos.example.com/callback"))

/** Every test client. */
val testClients = listOf(confidentialClient, publicClient, legacyClient, familyClient)

fun testConfig(): AppConfig = AppConfig(issuer = "http://localhost:8090")

/** Stores [clients] with their known test secrets. */
fun ClientRepository.seed(clients: List<Client> = testClients): ClientRepository = apply { clients.forEach { insert(it) } }

/** A fresh temporary folder. */
fun tempDir(): Path = Files.createTempDirectory("kodic-test")

/** A fresh SQLite database in a temporary folder. */
fun tempDatabase(): Database = openDatabase(tempDir().resolve("kodic.db"))

/** Fresh signing keys in a temporary folder. */
fun tempSigningKeys(clock: TestClock = TestClock()): SigningKeys =
    (SigningKeys.open(tempDir().resolve("signing-keys.json"), clock = clock.function) as ResultOf2.Success).value

/** Creates a user directly, without passkey. */
fun UserRepository.createTestUser(
    username: String = "alice",
    isAdmin: Boolean = false,
    email: String? = null,
    emailVerified: Boolean = false,
    groups: Set<String> = emptySet()
): User = (create(UUID.randomUUID(), username, Profile(username.replaceFirstChar { it.uppercase() }, email, emailVerified, groups), isAdmin) as ResultOf2.Success).value

/** A registration result as it would come out of a verified ceremony. */
fun fakeRegistration(): VerifiedRegistration =
    VerifiedRegistration(UUID.randomUUID().toString(), "cose", 0, backupEligible = true, backedUp = true, transports = listOf("internal"))

/** All services on a temporary database with [clock], the [clients] already stored. */
fun testServices(clock: TestClock = TestClock(), config: AppConfig = testConfig(), clients: List<Client> = testClients): Services =
    createServices(config, tempDatabase(), tempSigningKeys(clock), AuditLog(tempDir().resolve("audit"), clock.function), clock = clock.function)
        .also { it.clients.seed(clients) }
