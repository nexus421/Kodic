package bayern.kickner.kodic.oidc

import bayern.kickner.kodic.ResultOf2
import bayern.kickner.kodic.TestClock
import bayern.kickner.kodic.tempDir
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.jwk.KeyUse
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class SigningKeysTest {

    private val clock = TestClock()
    private val file = tempDir().resolve("signing-keys.json")

    private fun open() = (SigningKeys.open(file, clock = clock.function) as ResultOf2.Success).value

    @Test
    fun `the first start creates one key, the next start loads it`() {
        val first = open()
        assertTrue(first.createdOnStart)
        val second = open()
        assertFalse(second.createdOnStart)
        assertEquals(first.active.keyID, second.active.keyID)
        assertEquals(setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE), Files.getPosixFilePermissions(file))
        assertFalse(second.publicJwkSetJson.contains("\"d\""), "no private part in /jwks")
    }

    @Test
    fun `a broken file is an error and stays as it is`() {
        Files.writeString(file, "{ broken")
        assertIs<ResultOf2.Failure<String>>(SigningKeys.open(file, clock = clock.function))
        assertEquals("{ broken", Files.readString(file))
    }

    @Test
    fun `rotation publishes ahead, switches on time and retires the old key after the grace`() {
        val keys = open()
        val original = keys.active.keyID
        clock.advance(80.days)
        assertTrue(keys.rotateIfDue().isEmpty())

        clock.advance(8.days)
        val created = keys.rotateIfDue().single()
        assertIs<KeyChange.Created>(created)
        assertEquals(original, keys.active.keyID, "the new key does not sign yet")
        assertEquals(2, keys.published.size, "but it is already published")
        assertTrue(keys.rotateIfDue().isEmpty(), "only one pending key")

        clock.advance(2.days)
        assertEquals(created.kid, keys.active.keyID)
        assertTrue(keys.rotateIfDue().isEmpty())
        assertEquals(2, keys.published.size, "old key still published during the grace")

        clock.advance(1.days + 1.minutes)
        val removed = keys.rotateIfDue().single()
        assertEquals(KeyChange.Removed(original), removed)
        assertEquals(listOf(created.kid), keys.published.map { it.keyID })
        assertEquals(created.kid, open().active.keyID, "state survives a restart")
    }

    @Test
    fun `a manual rotation takes over at once and another process picks it up`() {
        val server = open()
        val before = server.active.keyID
        clock.advance(1.hours)
        val cli = open()
        val created = cli.rotateNow()

        Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 5_000))
        server.reloadIfChanged()
        assertEquals(created.kid, server.active.keyID)
        assertNotEquals(before, server.active.keyID)
        assertTrue(server.find(before) != null, "old key stays verifiable")
        clock.advance(1.days + 1.minutes)
        assertEquals(KeyChange.Removed(before), server.rotateIfDue().single())
    }

    @Test
    fun `a broken key file never quotes key material in the error`() {
        Files.writeString(file, """{"keys":[{"jwk":"{\"kty\":\"RSA\",\"d\":\"PRIVATE-PART\"}","createdAt":1,"activeFrom":1 broken""")
        val message = (SigningKeys.open(file, clock = clock.function) as ResultOf2.Failure).value
        assertContains(message, "could not be read")
        assertFalse(message.contains("PRIVATE-PART"), message)
    }

    @Test
    fun `an unreadable change is retried, not remembered as loaded`() {
        val server = open()
        val before = server.active.keyID
        clock.advance(1.hours)
        val created = open().rotateNow()
        val valid = Files.readAllBytes(file)
        val changed = java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 5_000)

        Files.writeString(file, "{ broken")
        Files.setLastModifiedTime(file, changed)
        server.reloadIfChanged()
        assertEquals(before, server.active.keyID, "keeps signing with the old key")

        Files.write(file, valid)
        Files.setLastModifiedTime(file, changed)
        server.reloadIfChanged()
        assertEquals(created.kid, server.active.keyID, "the fixed file is picked up with the same time")
    }

    @Test
    fun `a rotation never overwrites a change it could not read, and goes on once the file is fixed`() {
        val server = open()
        clock.advance(1.hours)
        val cliKey = open().rotateNow().kid
        val valid = Files.readAllBytes(file)
        val changed = java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 5_000)
        Files.writeString(file, "{ broken")
        Files.setLastModifiedTime(file, changed)
        server.reloadIfChanged()

        clock.advance(89.days)
        assertTrue(server.rotateIfDue().isEmpty(), "no rotation over a foreign change")
        assertEquals("{ broken", Files.readString(file), "the file is left alone")

        Files.write(file, valid)
        Files.setLastModifiedTime(file, changed)
        server.reloadIfChanged()
        assertEquals(cliKey, server.active.keyID)
        assertTrue(server.rotateIfDue().isNotEmpty(), "the fixed file rotates again")
        assertTrue(Files.readString(file).contains(cliKey), "the key of the other process survives")
    }

    @Test
    fun `the single key file of earlier versions is taken over`() {
        val legacy = file.resolveSibling("signing-key.json")
        val key = RSAKeyGenerator(2048).keyUse(KeyUse.SIGNATURE).algorithm(JWSAlgorithm.RS256).keyID("old").generate()
        Files.writeString(legacy, key.toJSONString())
        val keys = (SigningKeys.open(file, legacy, clock.function) as ResultOf2.Success).value
        assertEquals("old", keys.active.keyID)
        assertFalse(keys.createdOnStart)
        assertFalse(Files.exists(legacy))
    }
}
