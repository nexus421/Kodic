package bayern.kickner.kodic.passkey

import bayern.kickner.kodic.ResultOf2
import bayern.kickner.kodic.security.fromBase64Url
import bayern.kickner.kodic.security.toBase64Url
import bayern.kickner.kodic.user.User
import bayern.kickner.kodic.web.Services
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.UUID

/** A [SoftPasskey] registered for [user] through the real ceremony. */
internal fun Services.passkeyOf(user: User): SoftPasskey = SoftPasskey().also { passkey ->
    val binding = "user:${user.id}"
    val start = passkeyService.startRegistration(PendingIdentity(UUID.fromString(user.id), user.username, user.displayName), binding)
    val (_, registration) = (passkeyService.finishRegistration(start.ceremonyId, binding, passkey.register(start)) as ResultOf2.Success).value
    passkeys.add(user.id, registration, "Test")
}

private const val FLAG_USER_PRESENT = 0x01
private const val FLAG_USER_VERIFIED = 0x04
private const val FLAG_BACKUP_ELIGIBLE = 0x08
private const val FLAG_BACKED_UP = 0x10
private const val FLAG_ATTESTED_DATA = 0x40

/**
 * What browser and authenticator claim in one answer. The defaults are honest for `testConfig()`. A negative test
 * changes exactly one value, so nothing else can be the reason for a rejection.
 *
 * @property challenge URL-safe Base64, `null` takes the challenge of the ceremony.
 * @property type `type` in the client data, `null` takes the right one for the ceremony.
 * @property signer The key that signs a login, `null` takes the passkey's own key.
 * @property userHandle The user handle in a login answer, `null` takes the one from the registration.
 */
data class Answer(
    val origin: String = "http://localhost:8090",
    val rpId: String = "localhost",
    val userPresent: Boolean = true,
    val userVerified: Boolean = true,
    val counter: Int = 0,
    val challenge: String? = null,
    val type: String? = null,
    val signer: KeyPair? = null,
    val userHandle: ByteArray? = null,
    val sendUserHandle: Boolean = true
)

/**
 * A passkey in software (ES256, attestation `none`). It answers ceremonies in the JSON form `kodic.js` sends, and
 * unlike a real browser it also gives wrong answers, see [Answer].
 */
class SoftPasskey(val credentialId: ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) }) {
    private val keys = newKeyPair()
    private var userHandle = ByteArray(0)

    /** The answer of `navigator.credentials.create()` to [start]. Remembers the user handle for later logins. */
    fun register(start: CeremonyStart, answer: Answer = Answer()): String {
        val options = publicKeyOptions(start)
        userHandle = options.getValue("user").jsonObject.getValue("id").jsonPrimitive.content.fromBase64Url()
        val clientData = clientData(options, "webauthn.create", answer)
        val credentialData = ByteArray(16) + ByteBuffer.allocate(2).putShort(credentialId.size.toShort()).array() + credentialId + coseKey()
        val authenticatorData = authenticatorData(answer, FLAG_ATTESTED_DATA) + credentialData
        return credential(buildJsonObject {
            put("clientDataJSON", clientData.toBase64Url())
            put("attestationObject", attestationObject(authenticatorData).toBase64Url())
            put("transports", JsonArray(listOf(JsonPrimitive("internal"))))
        })
    }

    /** The answer of `navigator.credentials.get()` to [start]. */
    fun signIn(start: CeremonyStart, answer: Answer = Answer()): String {
        val clientData = clientData(publicKeyOptions(start), "webauthn.get", answer)
        val authenticatorData = authenticatorData(answer)
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign((answer.signer ?: keys).private)
            update(authenticatorData + sha256(clientData))
            sign()
        }
        return credential(buildJsonObject {
            put("clientDataJSON", clientData.toBase64Url())
            put("authenticatorData", authenticatorData.toBase64Url())
            put("signature", signature.toBase64Url())
            if (answer.sendUserHandle) put("userHandle", (answer.userHandle ?: userHandle).toBase64Url())
        })
    }

    private fun credential(response: JsonObject): String = buildJsonObject {
        put("type", "public-key")
        put("id", credentialId.toBase64Url())
        put("rawId", credentialId.toBase64Url())
        put("response", response)
        put("clientExtensionResults", JsonObject(emptyMap()))
    }.toString()

    private fun publicKeyOptions(start: CeremonyStart): JsonObject = Json.parseToJsonElement(start.optionsJson).jsonObject.getValue("publicKey").jsonObject

    private fun clientData(options: JsonObject, type: String, answer: Answer): ByteArray = buildJsonObject {
        put("type", answer.type ?: type)
        put("challenge", answer.challenge ?: options.getValue("challenge").jsonPrimitive.content)
        put("origin", answer.origin)
        put("crossOrigin", false)
    }.toString().toByteArray()

    private fun authenticatorData(answer: Answer, extraFlags: Int = 0): ByteArray {
        val present = if (answer.userPresent) FLAG_USER_PRESENT else 0
        val verified = if (answer.userVerified) FLAG_USER_VERIFIED else 0
        val flags = present or verified or FLAG_BACKUP_ELIGIBLE or FLAG_BACKED_UP or extraFlags
        return sha256(answer.rpId.toByteArray()) + flags.toByte() + ByteBuffer.allocate(4).putInt(answer.counter).array()
    }

    /** CBOR `{"fmt": "none", "attStmt": {}, "authData": <bytes>}`. */
    private fun attestationObject(authenticatorData: ByteArray): ByteArray =
        bytes(0xa3) + cborText("fmt") + cborText("none") + cborText("attStmt") + bytes(0xa0) + cborText("authData") +
            bytes(0x59, authenticatorData.size shr 8, authenticatorData.size and 0xff) + authenticatorData

    /** The public key as COSE: EC2, ES256, curve P-256, then x and y. */
    private fun coseKey(): ByteArray {
        val point = (keys.public as ECPublicKey).w
        return bytes(0xa5, 0x01, 0x02, 0x03, 0x26, 0x20, 0x01, 0x21, 0x58, 0x20) + coordinate(point.affineX) +
            bytes(0x22, 0x58, 0x20) + coordinate(point.affineY)
    }

    /** Helpers. */
    companion object {
        /** A fresh P-256 key pair. */
        fun newKeyPair(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

        private fun sha256(value: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(value)

        private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

        /** A CBOR text of at most 23 characters. */
        private fun cborText(value: String): ByteArray = bytes(0x60 + value.length) + value.toByteArray()

        /** Exactly 32 bytes, without the sign byte of [BigInteger] and with leading zeros. */
        private fun coordinate(value: BigInteger): ByteArray {
            val raw = value.toByteArray().takeLast(32).toByteArray()
            return ByteArray(32 - raw.size) + raw
        }
    }
}
