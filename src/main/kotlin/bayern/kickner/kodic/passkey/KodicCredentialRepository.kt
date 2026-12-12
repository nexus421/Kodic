package bayern.kickner.kodic.passkey

import bayern.kickner.kodic.db.Passkeys
import bayern.kickner.kodic.db.Users
import bayern.kickner.kodic.security.fromBase64Url
import bayern.kickner.kodic.security.toBytes
import bayern.kickner.kodic.security.toUuidOrNull
import com.yubico.webauthn.CredentialRepository
import com.yubico.webauthn.RegisteredCredential
import com.yubico.webauthn.data.PublicKeyCredentialDescriptor
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.util.Optional
import java.util.UUID
import com.yubico.webauthn.data.ByteArray as WebAuthnBytes

/**
 * Adapter between Yubico's [CredentialRepository] and the database. The user handle is the 16-byte form of the
 * user ID, the "username" in Yubico's terms is Kodic's username.
 */
class KodicCredentialRepository(private val db: Database) : CredentialRepository {

    override fun getCredentialIdsForUsername(username: String): Set<PublicKeyCredentialDescriptor> = transaction(db) {
        val userId = Users.selectAll().where { Users.username eq username }.singleOrNull()?.get(Users.id)
            ?: return@transaction emptySet()
        Passkeys.selectAll().where { Passkeys.userId eq userId }
            .map { PublicKeyCredentialDescriptor.builder().id(WebAuthnBytes(it[Passkeys.credentialId].fromBase64Url())).build() }
            .toSet()
    }

    override fun getUserHandleForUsername(username: String): Optional<WebAuthnBytes> = transaction(db) {
        val userId = Users.selectAll().where { Users.username eq username }.singleOrNull()?.get(Users.id)
        Optional.ofNullable(userId?.let { WebAuthnBytes(UUID.fromString(it).toBytes()) })
    }

    override fun getUsernameForUserHandle(userHandle: WebAuthnBytes): Optional<String> = transaction(db) {
        val userId = userHandle.bytes.toUuidOrNull()?.toString()
        val username = userId?.let { id -> Users.selectAll().where { Users.id eq id }.singleOrNull()?.get(Users.username) }
        Optional.ofNullable(username)
    }

    override fun lookup(credentialId: WebAuthnBytes, userHandle: WebAuthnBytes): Optional<RegisteredCredential> =
        Optional.ofNullable(lookupAll(credentialId).firstOrNull { it.userHandle == userHandle })

    override fun lookupAll(credentialId: WebAuthnBytes): Set<RegisteredCredential> = transaction(db) {
        Passkeys.selectAll().where { Passkeys.credentialId eq credentialId.base64Url }.map { it.toRegisteredCredential() }.toSet()
    }

    private fun ResultRow.toRegisteredCredential(): RegisteredCredential = RegisteredCredential.builder()
        .credentialId(WebAuthnBytes(this[Passkeys.credentialId].fromBase64Url()))
        .userHandle(WebAuthnBytes(UUID.fromString(this[Passkeys.userId]).toBytes()))
        .publicKeyCose(WebAuthnBytes(this[Passkeys.publicKeyCose].fromBase64Url()))
        .signatureCount(this[Passkeys.signatureCount])
        .build()
}
