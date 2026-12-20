package bayern.kickner.kodic.security

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

/** Bytes of every random token Kodic hands out (sessions, codes, access tokens, invites). 256 bit. */
private const val TOKEN_BYTES = 32

private val base64UrlEncoder = Base64.getUrlEncoder().withoutPadding()

/** Creates a fresh random token, URL-safe Base64 without padding (43 characters). */
fun newToken(random: SecureRandom): String {
    val bytes = ByteArray(TOKEN_BYTES)
    random.nextBytes(bytes)
    return base64UrlEncoder.encodeToString(bytes)
}

/** Encodes as URL-safe Base64 without padding. */
fun ByteArray.toBase64Url(): String = base64UrlEncoder.encodeToString(this)

/** Decodes URL-safe Base64, with or without padding. Throws on invalid input. */
fun String.fromBase64Url(): ByteArray = Base64.getUrlDecoder().decode(this)

/**
 * SHA-256 of [value] as lowercase hex. Every token is stored only in this form, so a copy of the database does not
 * contain a single usable token.
 */
fun sha256Hex(value: String): String = sha256Hex(value.toByteArray())

/** SHA-256 of [bytes] as lowercase hex. */
fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()

/** Compares two secrets in constant time, so the response time does not leak how many leading characters match. */
fun constantTimeEquals(expected: String, actual: String): Boolean =
    MessageDigest.isEqual(expected.toByteArray(), actual.toByteArray())

/** The PKCE `S256` transformation from RFC 7636: Base64url(SHA-256(ASCII(verifier))). */
fun s256Challenge(verifier: String): String =
    MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)).toBase64Url()

/** The 16 bytes of a UUID, used as WebAuthn user handle. It carries no personal data. */
fun UUID.toBytes(): ByteArray = ByteBuffer.allocate(16).putLong(mostSignificantBits).putLong(leastSignificantBits).array()

/** Reads a UUID from its 16 bytes, `null` for any other length. */
fun ByteArray.toUuidOrNull(): UUID? {
    if (size != 16) return null
    val buffer = ByteBuffer.wrap(this)
    return UUID(buffer.long, buffer.long)
}
