package bayern.kickner.kodic.passkey

import bayern.kickner.kodic.ResultOf2
import bayern.kickner.kodic.TestClock
import bayern.kickner.kodic.createTestUser
import bayern.kickner.kodic.security.toBase64Url
import bayern.kickner.kodic.security.toBytes
import bayern.kickner.kodic.testServices
import bayern.kickner.kodic.user.User
import bayern.kickner.kodic.web.SESSION_COOKIE
import bayern.kickner.kodic.web.kodic
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

/**
 * What Kodic must refuse: wrong passkey answers from [SoftPasskey]. Every rejected answer differs in one value from
 * an answer that is accepted, so a test cannot pass because the answer is broken in some other way.
 */
class PasskeyVerificationTest {

    private val services = testServices()
    private val service = services.passkeyService
    private val alice = services.users.createTestUser("alice", isAdmin = true)
    private val bob = services.users.createTestUser("bob")

    /** One wrong value each, for registration, login and step-up alike. */
    private val wrongAnswers = mapOf(
        "foreign origin" to Answer(origin = "https://evil.example"),
        "subdomain of the issuer" to Answer(origin = "http://evil.localhost:8090"),
        "other port" to Answer(origin = "http://localhost:8091"),
        "other scheme" to Answer(origin = "https://localhost:8090"),
        "foreign RP ID" to Answer(rpId = "evil.example"),
        "no user verification" to Answer(userVerified = false),
        "no user presence" to Answer(userPresent = false),
        "foreign challenge" to Answer(challenge = ByteArray(32).toBase64Url())
    )

    private fun binding(user: User) = "user:${user.id}"

    private fun startRegistration(user: User) =
        service.startRegistration(PendingIdentity(UUID.fromString(user.id), user.username, user.displayName), binding(user))

    private fun register(user: User, passkey: SoftPasskey, answer: Answer = Answer()): ResultOf2<Pair<PendingIdentity, VerifiedRegistration>, PasskeyError> {
        val start = startRegistration(user)
        return service.finishRegistration(start.ceremonyId, binding(user), passkey.register(start, answer))
    }

    /** A passkey stored for [user]. */
    private fun passkeyOf(user: User): SoftPasskey = SoftPasskey().also { passkey ->
        val registration = assertIs<ResultOf2.Success<Pair<PendingIdentity, VerifiedRegistration>>>(register(user, passkey)).value.second
        services.passkeys.add(user.id, registration, "Test")
    }

    private fun login(passkey: SoftPasskey, answer: Answer = Answer()): ResultOf2<User, PasskeyError> {
        val start = service.startLogin()
        return service.finishLogin(start.ceremonyId, passkey.signIn(start, answer))
    }

    private fun confirm(user: User, passkey: SoftPasskey, answer: Answer = Answer()): ResultOf2<Unit, PasskeyError> {
        val start = service.startConfirmation(user)
        return service.finishConfirmation(start.ceremonyId, passkey.signIn(start, answer), user)
    }

    private fun assertFails(expected: PasskeyError, result: ResultOf2<*, PasskeyError>, case: String? = null) =
        assertEquals(expected, (result as? ResultOf2.Failure)?.value, case)

    // Registration

    @Test
    fun `a registration with one wrong value is refused`() {
        assertIs<ResultOf2.Success<*>>(register(alice, SoftPasskey()))
        wrongAnswers.forEach { (case, answer) -> assertFails(PasskeyError.InvalidResponse, register(alice, SoftPasskey(), answer), case) }
        assertFails(PasskeyError.InvalidResponse, register(alice, SoftPasskey(), Answer(type = "webauthn.get")), "login answer")
    }

    @Test
    fun `a registration works once and only for whoever started it`() {
        val passkey = SoftPasskey()
        val start = startRegistration(alice)
        val answer = passkey.register(start)
        assertIs<ResultOf2.Success<*>>(service.finishRegistration(start.ceremonyId, binding(alice), answer))
        assertFails(PasskeyError.CeremonyExpired, service.finishRegistration(start.ceremonyId, binding(alice), answer))

        val foreign = startRegistration(alice)
        assertFails(PasskeyError.CeremonyExpired, service.finishRegistration(foreign.ceremonyId, binding(bob), SoftPasskey().register(foreign)))
    }

    @Test
    fun `the credential ID of another account cannot be registered again`() {
        val alices = passkeyOf(alice)
        assertFails(PasskeyError.InvalidResponse, register(bob, SoftPasskey(alices.credentialId)))
    }

    // Login

    @Test
    fun `a login gives the owner of the passkey`() {
        val alices = passkeyOf(alice)
        val bobs = passkeyOf(bob)
        assertEquals(alice.id, assertIs<ResultOf2.Success<User>>(login(alices)).value.id)
        assertEquals(bob.id, assertIs<ResultOf2.Success<User>>(login(bobs)).value.id)
    }

    @Test
    fun `a login with one wrong value is refused`() {
        val passkey = passkeyOf(alice)
        assertIs<ResultOf2.Success<*>>(login(passkey))
        wrongAnswers.forEach { (case, answer) -> assertFails(PasskeyError.InvalidResponse, login(passkey, answer), case) }
        assertFails(PasskeyError.InvalidResponse, login(passkey, Answer(type = "webauthn.create")), "registration answer")
        assertFails(PasskeyError.InvalidResponse, login(passkey, Answer(signer = SoftPasskey.newKeyPair())), "signature of another key")
        assertFails(PasskeyError.InvalidResponse, login(passkey, Answer(sendUserHandle = false)), "no user handle")
    }

    @Test
    fun `a passkey cannot sign in as another user`() {
        passkeyOf(alice)
        val bobs = passkeyOf(bob)
        val asAlice = Answer(userHandle = UUID.fromString(alice.id).toBytes())
        assertIs<ResultOf2.Failure<*>>(login(bobs, asAlice))
        assertIs<ResultOf2.Success<*>>(login(bobs))
    }

    @Test
    fun `a passkey that was never stored or was removed cannot sign in`() {
        val stored = passkeyOf(alice)
        val never = SoftPasskey()
        register(alice, never)
        assertIs<ResultOf2.Failure<*>>(login(never))

        passkeyOf(alice)
        assertIs<ResultOf2.Success<*>>(login(stored))
        val row = services.passkeys.listForUser(alice.id).first { it.lastUsedAt != null }
        assertIs<ResultOf2.Success<*>>(services.passkeys.delete(alice.id, row.id))
        assertIs<ResultOf2.Failure<*>>(login(stored))
    }

    @Test
    fun `a disabled user cannot sign in`() {
        val passkey = passkeyOf(bob)
        services.users.setDisabled(bob.id, disabled = true, actingUserId = alice.id)
        assertFails(PasskeyError.UserDisabled, login(passkey))
    }

    @Test
    fun `a login answer works only once`() {
        val passkey = passkeyOf(alice)
        val start = service.startLogin()
        val answer = passkey.signIn(start)
        assertIs<ResultOf2.Success<*>>(service.finishLogin(start.ceremonyId, answer))
        assertFails(PasskeyError.CeremonyExpired, service.finishLogin(start.ceremonyId, answer))
        assertFails(PasskeyError.InvalidResponse, service.finishLogin(service.startLogin().ceremonyId, answer), "old answer in a new ceremony")
    }

    @Test
    fun `an expired login is refused`() {
        val passkey = passkeyOf(alice)
        val clock = TestClock()
        val relyingParty = createRelyingParty(services.config, KodicCredentialRepository(services.db))
        val timed = PasskeyService(relyingParty, services.passkeys, services.users, assertions = CeremonyStore(CEREMONY_TTL, clock = clock.function))

        val inTime = timed.startLogin()
        clock.advance(CEREMONY_TTL - 1.seconds)
        assertIs<ResultOf2.Success<*>>(timed.finishLogin(inTime.ceremonyId, passkey.signIn(inTime)))

        val late = timed.startLogin()
        clock.advance(CEREMONY_TTL)
        assertFails(PasskeyError.CeremonyExpired, timed.finishLogin(late.ceremonyId, passkey.signIn(late)))
    }

    @Test
    fun `a signature counter that does not grow hints at a copy and is refused`() {
        val passkey = passkeyOf(alice)
        assertIs<ResultOf2.Success<*>>(login(passkey), "synced passkeys always send 0")
        assertIs<ResultOf2.Success<*>>(login(passkey, Answer(counter = 5)))
        assertFails(PasskeyError.InvalidResponse, login(passkey, Answer(counter = 5)), "same counter")
        assertFails(PasskeyError.InvalidResponse, login(passkey, Answer(counter = 4)), "lower counter")
        assertIs<ResultOf2.Success<*>>(login(passkey, Answer(counter = 6)))
    }

    // Step-up

    @Test
    fun `a confirmation with one wrong value is refused`() {
        val passkey = passkeyOf(alice)
        assertIs<ResultOf2.Success<*>>(confirm(alice, passkey))
        wrongAnswers.forEach { (case, answer) -> assertFails(PasskeyError.InvalidResponse, confirm(alice, passkey, answer), case) }
        assertFails(PasskeyError.InvalidResponse, confirm(alice, passkey, Answer(signer = SoftPasskey.newKeyPair())), "signature of another key")
    }

    @Test
    fun `nobody confirms for another account`() {
        passkeyOf(alice)
        val bobs = passkeyOf(bob)
        assertIs<ResultOf2.Success<*>>(confirm(bob, bobs))
        assertFails(PasskeyError.InvalidResponse, confirm(alice, bobs), "passkey of another account")

        val bobsCeremony = service.startConfirmation(bob)
        assertFails(PasskeyError.CeremonyExpired, service.finishConfirmation(bobsCeremony.ceremonyId, bobs.signIn(bobsCeremony), alice), "ceremony of another account")
    }

    @Test
    fun `a login is no confirmation and a confirmation is no login`() {
        val passkey = passkeyOf(alice)
        val login = service.startLogin()
        assertFails(PasskeyError.CeremonyExpired, service.finishConfirmation(login.ceremonyId, passkey.signIn(login), alice))
        val confirmation = service.startConfirmation(alice)
        assertFails(PasskeyError.CeremonyExpired, service.finishLogin(confirmation.ceremonyId, passkey.signIn(confirmation)))
    }

    // Over HTTP

    @Test
    fun `only a right answer from the own origin gives a session cookie`(): Unit = testApplication {
        application { kodic(services) }
        val passkey = passkeyOf(alice)

        suspend fun HttpClient.finish(answer: Answer, origin: String = services.config.origin): HttpResponse {
            val start = service.startLogin()
            return post("/login/finish") {
                header(HttpHeaders.Origin, origin)
                setBody("""{"ceremonyId":"${start.ceremonyId}","credential":${passkey.signIn(start, answer)}}""")
            }
        }

        val unverified = client.finish(Answer(userVerified = false))
        assertEquals(HttpStatusCode.BadRequest, unverified.status)
        assertNull(unverified.headers[HttpHeaders.SetCookie])

        val foreign = client.finish(Answer(), origin = "https://evil.example")
        assertEquals(HttpStatusCode.Forbidden, foreign.status)
        assertNull(foreign.headers[HttpHeaders.SetCookie])

        val right = client.finish(Answer())
        assertEquals(HttpStatusCode.OK, right.status)
        assertContains(assertNotNull(right.headers[HttpHeaders.SetCookie]), SESSION_COOKIE)
    }
}
