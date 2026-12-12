package bayern.kickner.kodic

import bayern.kickner.kodic.audit.AuditAction
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs

class MainArgsTest {

    @Test
    fun `the config path comes from the config argument`() {
        assertEquals("config.json", configPathOf(arrayOf()))
        assertEquals("config.json", configPathOf(arrayOf("check")))
        assertEquals("/etc/kodic/config.json", configPathOf(arrayOf("config=/etc/kodic/config.json", "check")))
        assertEquals("b.json", configPathOf(arrayOf("config=a.json", "config=b.json")))
        assertEquals("config.json", configPathOf(arrayOf("config=")))
        assertEquals("with=equals.json", configPathOf(arrayOf("config=with=equals.json")))
    }

    @Test
    fun `commands are parsed, unknown and double ones rejected`() {
        assertEquals(Arguments("config.json", Command.Serve), (parseArguments(arrayOf()) as ResultOf2.Success).value)
        assertEquals(Command.Check, (parseArguments(arrayOf("check")) as ResultOf2.Success).value.command)
        assertEquals(Command.RotateKey, (parseArguments(arrayOf("config=x.json", "rotate-key")) as ResultOf2.Success).value.command)
        assertEquals(Command.Recover("alice"), (parseArguments(arrayOf("recover=Alice")) as ResultOf2.Success).value.command)
        assertContains((parseArguments(arrayOf("serve")) as ResultOf2.Failure).value, "Unknown argument")
        assertContains((parseArguments(arrayOf("recover=")) as ResultOf2.Failure).value, "Unknown argument")
        assertContains((parseArguments(arrayOf("check", "rotate-key")) as ResultOf2.Failure).value, "Only one command")
    }

    @Test
    fun `recover creates a passkey link for a known user only`() {
        val services = testServices()
        val user = services.users.createTestUser("alice")
        val link = (createRecoveryLink(services, "alice") as ResultOf2.Success).value
        assertEquals(user.id, link.user.id)
        val token = link.url.substringAfterLast("/")
        assertIs<bayern.kickner.kodic.user.InviteKind.AddPasskey>(services.invites.peek(token)!!.kind)
        assertEquals(AuditAction.RECOVERY_LINK_CREATED, services.audit.query().entries.single().action)
        assertIs<ResultOf2.Failure<String>>(createRecoveryLink(services, "nobody"))
    }
}
