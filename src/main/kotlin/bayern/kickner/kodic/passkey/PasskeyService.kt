package bayern.kickner.kodic.passkey

import bayern.kickner.kodic.config.AppConfig
import bayern.kickner.kodic.security.toBytes
import bayern.kickner.kodic.security.toUuidOrNull
import bayern.kickner.kodic.user.User
import bayern.kickner.kodic.user.UserRepository
import bayern.kickner.klogger.warnLog
import com.yubico.webauthn.AssertionRequest
import com.yubico.webauthn.CredentialRepository
import com.yubico.webauthn.FinishAssertionOptions
import com.yubico.webauthn.FinishRegistrationOptions
import com.yubico.webauthn.RelyingParty
import com.yubico.webauthn.StartAssertionOptions
import com.yubico.webauthn.StartRegistrationOptions
import com.yubico.webauthn.data.AuthenticatorSelectionCriteria
import com.yubico.webauthn.data.PublicKeyCredential
import com.yubico.webauthn.data.PublicKeyCredentialCreationOptions
import com.yubico.webauthn.data.RelyingPartyIdentity
import com.yubico.webauthn.data.ResidentKeyRequirement
import com.yubico.webauthn.data.UserIdentity
import com.yubico.webauthn.data.UserVerificationRequirement
import bayern.kickner.kodic.ResultOf2
import java.util.UUID
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import com.yubico.webauthn.data.ByteArray as WebAuthnBytes

/**
 * How long the browser shows one passkey dialog. Sent as `timeout` in every ceremony, the countdown ring of the
 * sign-in pages runs for the same time.
 */
val PASSKEY_TIMEOUT = 60.seconds

/** How long the server keeps a started ceremony. Longer than [PASSKEY_TIMEOUT] so a slow network never cuts it short. */
val CEREMONY_TTL = 5.minutes

/** Expected failures of passkey operations, each with a message for the UI. */
sealed class PasskeyError(val message: String) {
    /** The ceremony is unknown, expired, used or was started by someone else. */
    data object CeremonyExpired : PasskeyError("This attempt expired. Please try again.")
    /** The browser's answer failed verification. */
    data object InvalidResponse : PasskeyError("The passkey response could not be verified.")
    /** No stored passkey has this credential ID. */
    data object UnknownCredential : PasskeyError("This passkey is not registered here.")
    /** The passkey belongs to a disabled account. */
    data object UserDisabled : PasskeyError("This account is disabled.")
    /** Removing it would leave the account without a passkey. */
    data object LastPasskey : PasskeyError("The last passkey of an account cannot be removed.")
}

/**
 * The account a passkey is being created for. For an invite the user does not exist yet, so the ID is chosen
 * here and later used for the new row.
 *
 * @property email Only used by the first-admin setup, where the admin types his own profile.
 */
data class PendingIdentity(val userId: UUID, val username: String, val displayName: String, val email: String? = null)

/**
 * A running registration.
 *
 * @property binding Ties the ceremony to whoever started it (`invite:<hash>` or `user:<id>`), so a ceremony
 * started for one invite cannot finish another.
 */
data class RegistrationCeremony(
    val options: PublicKeyCredentialCreationOptions,
    val identity: PendingIdentity,
    val binding: String
)

/**
 * The start of a ceremony as sent to the browser.
 *
 * @property optionsJson `{"publicKey": {...}}` in the JSON form of the WebAuthn specification, binary values as
 * URL-safe Base64. `webauthn.js` decodes it.
 */
data class CeremonyStart(val ceremonyId: String, val optionsJson: String)

/** Builds the WebAuthn relying party for [config]: RP ID and the single allowed origin come from the issuer. */
fun createRelyingParty(config: AppConfig, credentials: CredentialRepository): RelyingParty = RelyingParty.builder()
    .identity(RelyingPartyIdentity.builder().id(config.rpId).name(config.rpName).build())
    .credentialRepository(credentials)
    .origins(setOf(config.origin))
    .build()

/**
 * Registration and login with passkeys, a thin layer over Yubico's [RelyingParty].
 *
 * Every passkey is a discoverable credential with required user verification (PIN, biometrics), so login needs
 * no username and the passkey alone is two factors.
 */
class PasskeyService(
    private val relyingParty: RelyingParty,
    private val passkeys: PasskeyRepository,
    private val users: UserRepository,
    private val registrations: CeremonyStore<RegistrationCeremony> = CeremonyStore(CEREMONY_TTL),
    private val assertions: CeremonyStore<AssertionRequest> = CeremonyStore(CEREMONY_TTL),
    private val confirmations: CeremonyStore<Pair<AssertionRequest, String>> = CeremonyStore(CEREMONY_TTL)
) {

    /**
     * Starts creating a passkey for [identity]. Existing passkeys of the user are excluded by the library. A new start
     * ends the running registration of the same [binding], so one account or invite holds at most one entry.
     */
    fun startRegistration(identity: PendingIdentity, binding: String): CeremonyStart {
        val user = UserIdentity.builder()
            .name(identity.username)
            .displayName(identity.displayName)
            .id(WebAuthnBytes(identity.userId.toBytes()))
            .build()
        val selection = AuthenticatorSelectionCriteria.builder()
            .residentKey(ResidentKeyRequirement.REQUIRED)
            .userVerification(UserVerificationRequirement.REQUIRED)
            .build()
        val options = relyingParty.startRegistration(
            StartRegistrationOptions.builder().user(user).authenticatorSelection(selection).timeout(PASSKEY_TIMEOUT.inWholeMilliseconds).build()
        )
        registrations.removeIf { it.binding == binding }
        val ceremonyId = registrations.put(RegistrationCeremony(options, identity, binding))
        return CeremonyStart(ceremonyId, options.toCredentialsCreateJson())
    }

    /**
     * Verifies the browser's answer to [startRegistration]. Nothing is stored, the caller does that together with
     * its own changes (e.g. creating the user).
     */
    fun finishRegistration(
        ceremonyId: String,
        binding: String,
        credentialJson: String
    ): ResultOf2<Pair<PendingIdentity, VerifiedRegistration>, PasskeyError> {
        val ceremony = registrations.take(ceremonyId) ?: return ResultOf2.Failure(PasskeyError.CeremonyExpired)
        if (ceremony.binding != binding) return ResultOf2.Failure(PasskeyError.CeremonyExpired)

        val result = runCatching {
            val response = PublicKeyCredential.parseRegistrationResponseJson(credentialJson)
            relyingParty.finishRegistration(FinishRegistrationOptions.builder().request(ceremony.options).response(response).build())
        }.getOrElse {
            warnLog { "Passkey registration rejected: ${it.message}" }
            return ResultOf2.Failure(PasskeyError.InvalidResponse)
        }

        // Yubico marks the backup flags as EXPERIMENTAL through @Deprecated, there is no replacement yet
        @Suppress("DEPRECATION")
        val registration = VerifiedRegistration(
            credentialId = result.keyId.id.base64Url,
            publicKeyCose = result.publicKeyCose.base64Url,
            signatureCount = result.signatureCount,
            backupEligible = result.isBackupEligible,
            backedUp = result.isBackedUp,
            transports = result.keyId.transports.map { set -> set.map { it.id } }.orElse(emptyList())
        )
        return ResultOf2.Success(ceremony.identity to registration)
    }

    /** Starts a login without username: the browser offers every passkey it has for this RP. */
    fun startLogin(): CeremonyStart {
        val request = relyingParty.startAssertion(
            StartAssertionOptions.builder().userVerification(UserVerificationRequirement.REQUIRED).timeout(PASSKEY_TIMEOUT.inWholeMilliseconds).build()
        )
        val ceremonyId = assertions.put(request)
        return CeremonyStart(ceremonyId, request.toCredentialsGetJson())
    }

    /**
     * Verifies a login. The library checks challenge, origin, RP ID, user verification, signature and signature
     * counter (a counter that goes backwards hints at a cloned authenticator and fails the login).
     */
    fun finishLogin(ceremonyId: String, credentialJson: String): ResultOf2<User, PasskeyError> {
        val request = assertions.take(ceremonyId) ?: return ResultOf2.Failure(PasskeyError.CeremonyExpired)

        val result = runCatching {
            val response = PublicKeyCredential.parseAssertionResponseJson(credentialJson)
            relyingParty.finishAssertion(FinishAssertionOptions.builder().request(request).response(response).build())
        }.getOrElse {
            warnLog { "Passkey login rejected: ${it.message}" }
            val unknown = it.message.orEmpty().contains("Unknown credential", ignoreCase = true)
            return ResultOf2.Failure(if (unknown) PasskeyError.UnknownCredential else PasskeyError.InvalidResponse)
        }
        if (result.isSuccess.not()) return ResultOf2.Failure(PasskeyError.InvalidResponse)

        val userId = result.credential.userHandle.bytes.toUuidOrNull()?.toString()
        val user = userId?.let { users.findById(it) } ?: return ResultOf2.Failure(PasskeyError.UnknownCredential)
        if (user.disabled) return ResultOf2.Failure(PasskeyError.UserDisabled)

        // Yubico marks the backup flags as EXPERIMENTAL through @Deprecated, there is no replacement yet
        @Suppress("DEPRECATION")
        val backedUp = result.isBackedUp
        passkeys.recordUse(result.credential.credentialId.base64Url, result.signatureCount, backedUp)
        return ResultOf2.Success(user)
    }

    /**
     * Starts a fresh confirmation of the signed-in [user] before a sensitive change (step-up). Only the passkeys of
     * [user] are offered, user verification is required as on login.
     */
    fun startConfirmation(user: User): CeremonyStart {
        val request = relyingParty.startAssertion(
            StartAssertionOptions.builder().username(user.username).userVerification(UserVerificationRequirement.REQUIRED)
                .timeout(PASSKEY_TIMEOUT.inWholeMilliseconds).build()
        )
        val ceremonyId = confirmations.put(request to user.id)
        return CeremonyStart(ceremonyId, request.toCredentialsGetJson())
    }

    /**
     * Verifies a confirmation started with [startConfirmation]. It fails unless the ceremony was started for [user]
     * and the passkey belongs to [user], so a confirmation cannot be borrowed from another account.
     */
    fun finishConfirmation(ceremonyId: String, credentialJson: String, user: User): ResultOf2<Unit, PasskeyError> {
        val (request, userId) = confirmations.take(ceremonyId) ?: return ResultOf2.Failure(PasskeyError.CeremonyExpired)
        if (userId != user.id) return ResultOf2.Failure(PasskeyError.CeremonyExpired)

        val result = runCatching {
            val response = PublicKeyCredential.parseAssertionResponseJson(credentialJson)
            relyingParty.finishAssertion(FinishAssertionOptions.builder().request(request).response(response).build())
        }.getOrElse {
            warnLog { "Passkey confirmation rejected: ${it.message}" }
            return ResultOf2.Failure(PasskeyError.InvalidResponse)
        }
        val owner = result.credential.userHandle.bytes.toUuidOrNull()?.toString()
        if (result.isSuccess.not() || owner != user.id) return ResultOf2.Failure(PasskeyError.InvalidResponse)

        @Suppress("DEPRECATION")
        val backedUp = result.isBackedUp
        passkeys.recordUse(result.credential.credentialId.base64Url, result.signatureCount, backedUp)
        return ResultOf2.Success(Unit)
    }
}
