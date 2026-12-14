package bayern.kickner.kodic.passkey

import bayern.kickner.kodic.ResultOf2
import bayern.kickner.kodic.testServices
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals

class PasskeyServiceTest {

    private val services = testServices()
    private val alice = PendingIdentity(UUID.randomUUID(), "alice", "Alice")
    private val bob = PendingIdentity(UUID.randomUUID(), "bob", "Bob")

    private fun failure(ceremonyId: String, binding: String) =
        (services.passkeyService.finishRegistration(ceremonyId, binding, "{}") as ResultOf2.Failure).value

    @Test
    fun `a new registration start ends the running one of the same binding only`() {
        val first = services.passkeyService.startRegistration(alice, "user:alice")
        val other = services.passkeyService.startRegistration(bob, "user:bob")
        val second = services.passkeyService.startRegistration(alice, "user:alice")

        assertEquals(PasskeyError.CeremonyExpired, failure(first.ceremonyId, "user:alice"))
        assertEquals(PasskeyError.InvalidResponse, failure(second.ceremonyId, "user:alice"))
        assertEquals(PasskeyError.InvalidResponse, failure(other.ceremonyId, "user:bob"))
    }
}
