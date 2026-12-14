package bayern.kickner.kodic.user

import bayern.kickner.kodic.TestClock
import bayern.kickner.kodic.createTestUser
import bayern.kickner.kodic.fakeRegistration
import bayern.kickner.kodic.passkey.PasskeyError
import bayern.kickner.kodic.passkey.MAX_LABEL_LENGTH
import bayern.kickner.kodic.passkey.PasskeyRepository
import bayern.kickner.kodic.passkey.cleanPasskeyLabel
import bayern.kickner.kodic.tempDatabase
import bayern.kickner.kodic.ResultOf2
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.hours

class InviteAndUserTest {

    private val clock = TestClock()
    private val db = tempDatabase()
    private val users = UserRepository(db, clock.function)
    private val passkeys = PasskeyRepository(db, clock.function)
    private val invites = InviteService(db, users, passkeys, 24.hours, clock.function)

    @Test
    fun `an invite works exactly once`() {
        val issued = (invites.createNewUserInvite("bob", Profile("Bob"), isAdmin = false) as ResultOf2.Success).value
        val invite = assertNotNull(invites.peek(issued.token))
        val identity = (invites.identityFor(invite, null) as ResultOf2.Success).value

        assertIs<ResultOf2.Success<User>>(invites.redeem(issued.token, identity, fakeRegistration(), "Phone"))
        assertIs<ResultOf2.Failure<InviteError>>(invites.redeem(issued.token, identity, fakeRegistration(), "Phone"))
        assertNull(invites.peek(issued.token))
        assertEquals(1, passkeys.listForUser(identity.userId.toString()).size)
    }

    @Test
    fun `an expired invite is gone`() {
        val issued = (invites.createNewUserInvite("bob", Profile("Bob"), isAdmin = false) as ResultOf2.Success).value
        clock.advance(25.hours)
        assertNull(invites.peek(issued.token))
    }

    @Test
    fun `only the newest setup invite is valid`() {
        val first = assertNotNull(invites.createAdminSetupInviteIfNoUsers())
        val second = assertNotNull(invites.createAdminSetupInviteIfNoUsers())
        assertNull(invites.peek(first.token))
        assertNotNull(invites.peek(second.token))
    }

    @Test
    fun `no setup invite once a user exists`() {
        users.createTestUser()
        assertNull(invites.createAdminSetupInviteIfNoUsers())
    }

    @Test
    fun `the setup profile is checked like a new user`() {
        val issued = assertNotNull(invites.createAdminSetupInviteIfNoUsers())
        val invite = assertNotNull(invites.peek(issued.token))
        val bad = invites.identityFor(invite, SetupProfile("X", "Marvin", null))
        assertIs<ResultOf2.Failure<UserError>>(bad)

        val identity = (invites.identityFor(invite, SetupProfile("marvin", "Marvin", "m@example.com")) as ResultOf2.Success).value
        val user = (invites.redeem(issued.token, identity, fakeRegistration(), "") as ResultOf2.Success).value
        assertEquals("marvin", user.username)
        assertEquals(true, user.isAdmin)
    }

    @Test
    fun `the last admin stays and nobody disables himself`() {
        val admin = users.createTestUser("root", isAdmin = true)
        val other = users.createTestUser("eve", isAdmin = true)
        assertEquals(UserError.SelfAction, (users.setDisabled(admin.id, true, admin.id) as ResultOf2.Failure).value)
        assertIs<ResultOf2.Success<User>>(users.setDisabled(other.id, true, admin.id))
        assertEquals(UserError.SelfAction, (users.delete(admin.id, admin.id) as ResultOf2.Failure).value)
        assertEquals(UserError.LastAdmin, (users.delete(admin.id, other.id) as ResultOf2.Failure).value)
    }

    @Test
    fun `any user can become an equal admin, but nobody changes his own role and the last admin stays`() {
        val root = users.createTestUser("root", isAdmin = true)
        val mia = users.createTestUser("mia")
        assertFalse(mia.isAdmin)

        assertEquals(UserError.SelfRole, (users.setAdmin(root.id, false, root.id) as ResultOf2.Failure).value)
        assertTrue((users.setAdmin(mia.id, true, root.id) as ResultOf2.Success).value.isAdmin)
        assertTrue(users.findById(mia.id)!!.isAdmin)
        assertEquals(2, users.countActiveAdmins())

        assertFalse((users.setAdmin(root.id, false, mia.id) as ResultOf2.Success).value.isAdmin)
        assertEquals(UserError.LastAdmin, (users.setAdmin(mia.id, false, root.id) as ResultOf2.Failure).value)
        assertTrue(users.findById(mia.id)!!.isAdmin)
        assertEquals(UserError.NotFound, (users.setAdmin("missing", true, mia.id) as ResultOf2.Failure).value)
    }

    @Test
    fun `an email belongs to one user only`() {
        users.createTestUser("anna", email = "same@example.com")
        val second = users.createTestUser("bert")
        assertEquals(UserError.EmailTaken, (users.update(second.id, Profile("B", "same@example.com")) as ResultOf2.Failure).value)
    }

    @Test
    fun `a too long email is a message, not an exception`() {
        val bert = users.createTestUser("bert")
        val long = "a".repeat(250) + "@example.com"
        assertEquals(UserError.InvalidEmail, (users.update(bert.id, Profile("B", long)) as ResultOf2.Failure).value)
    }

    @Test
    fun `audit and storage use the same passkey label`() {
        val alice = users.createTestUser()
        val label = "  " + "x".repeat(300) + " "
        assertEquals(cleanPasskeyLabel(label), passkeys.add(alice.id, fakeRegistration(), label).label)
        assertEquals(MAX_LABEL_LENGTH, cleanPasskeyLabel(label).length)
        assertEquals("Passkey", cleanPasskeyLabel("   "))
    }

    @Test
    fun `the last passkey cannot be removed`() {
        val user = users.createTestUser()
        val first = passkeys.add(user.id, fakeRegistration(), "One")
        assertEquals(PasskeyError.LastPasskey, (passkeys.delete(user.id, first.id) as ResultOf2.Failure).value)
        passkeys.add(user.id, fakeRegistration(), "Two")
        assertIs<ResultOf2.Success<*>>(passkeys.delete(user.id, first.id))
    }

    @Test
    fun `an invite carries mail status and groups into the new account`() {
        val profile = Profile("Mia", "mia@example.com", emailVerified = true, groups = setOf("family"))
        val issued = (invites.createNewUserInvite("mia", profile, isAdmin = false) as ResultOf2.Success).value
        assertEquals(listOf("mia"), invites.openInvites().map { it.username })
        val invite = assertNotNull(invites.peek(issued.token))
        val identity = (invites.identityFor(invite, null) as ResultOf2.Success).value
        val user = (invites.redeem(issued.token, identity, fakeRegistration(), "Phone") as ResultOf2.Success).value

        assertEquals(setOf("family"), user.groups)
        assertTrue(user.emailVerified)
        assertEquals(user, users.findById(user.id))
        assertTrue(invites.openInvites().isEmpty())
    }

    @Test
    fun `a new passkey link replaces the older one of the same user only`() {
        val alice = users.createTestUser()
        val bob = users.createTestUser("bob")
        val first = invites.createAddPasskeyInvite(alice)
        val other = invites.createAddPasskeyInvite(bob)
        val second = invites.createAddPasskeyInvite(alice)
        assertNull(invites.peek(first.token))
        assertNotNull(invites.peek(second.token))
        assertNotNull(invites.peek(other.token))
    }

    @Test
    fun `an open invite can be revoked`() {
        val issued = (invites.createNewUserInvite("tom", Profile("Tom"), isAdmin = false) as ResultOf2.Success).value
        val open = invites.openInvites().single()
        assertEquals("tom", invites.revoke(open.id)?.username)
        assertNull(invites.peek(issued.token))
        assertNull(invites.revoke(open.id))
    }

    @Test
    fun `groups are checked and a mail status needs a mail`() {
        val user = users.createTestUser("lena")
        assertEquals(UserError.InvalidGroup, (users.update(user.id, Profile("Lena", groups = setOf("Bad Group"))) as ResultOf2.Failure).value)
        assertEquals(UserError.InvalidGroup, (users.update(user.id, Profile("Lena", groups = (1..21).map { "g$it" }.toSet())) as ResultOf2.Failure).value)
        val updated = (users.update(user.id, Profile("Lena", null, emailVerified = true, groups = setOf("b", "a"))) as ResultOf2.Success).value
        assertFalse(updated.emailVerified)
        assertEquals(setOf("a", "b"), users.findById(user.id)!!.groups)
    }

    @Test
    fun `group input is split by commas and spaces`() {
        assertEquals(setOf("family", "grafana-admins", "x"), parseGroups(" Family, grafana-admins  x,,"))
        assertTrue(parseGroups(null).isEmpty())
        assertEquals("a b", joinGroups(setOf("b", "a")))
        assertEquals(setOf("a", "b"), splitGroups("a b"))
    }
}
