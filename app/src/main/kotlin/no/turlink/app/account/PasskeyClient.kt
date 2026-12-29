package no.turlink.app.account

import android.app.Activity
import androidx.credentials.CreatePublicKeyCredentialRequest
import androidx.credentials.CreatePublicKeyCredentialResponse
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetPublicKeyCredentialOption
import androidx.credentials.PublicKeyCredential
import androidx.credentials.exceptions.CreateCredentialCancellationException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.CreateCredentialProviderConfigurationException
import androidx.credentials.exceptions.CreateCredentialUnsupportedException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import androidx.credentials.exceptions.domerrors.InvalidStateError
import androidx.credentials.exceptions.publickeycredential.CreatePublicKeyCredentialDomException
import java.lang.ref.WeakReference

/** What the device answered when asked to use or make a passkey. */
sealed interface PasskeyOutcome {
    /** The WebAuthn response as JSON text, to send to the server unchanged. */
    data class Answered(
        val responseJson: String,
    ) : PasskeyOutcome

    /** The user closed the system sheet. Not an error: nothing is shown. */
    data object Cancelled : PasskeyOutcome

    /** The device holds no passkey for TurLink (login only). */
    data object NoPasskey : PasskeyOutcome

    /** The device already holds a passkey for this account (adding only). */
    data object AlreadyRegistered : PasskeyOutcome

    /** The device has no passkey service: no Play Services, or no credential provider. */
    data object Unsupported : PasskeyOutcome

    /**
     * The ceremony did not finish for another reason. That includes an app the site does not vouch
     * for: a debug build, or any build before `assetlinks.json` lists its certificate.
     */
    data object Failed : PasskeyOutcome
}

/**
 * The device half of a passkey ceremony, behind an interface so that the flows are tested without
 * a device (and because a real ceremony cannot run against anything but `https://turlink.no`).
 */
interface PasskeyClient {
    /** Asks for a passkey to log in with. [publicKeyJson] is `publicKey` of `POST /api/auth/passkey/options`. */
    suspend fun authenticate(publicKeyJson: String): PasskeyOutcome

    /** Makes a passkey on this device. [publicKeyJson] is `publicKey` of `POST /api/passkeys/options`. */
    suspend fun register(publicKeyJson: String): PasskeyOutcome
}

/**
 * [PasskeyClient] on AndroidX Credential Manager.
 *
 * Needs an [Activity] because the system sheet is shown on top of it, but holds it **weakly**: a
 * ceremony runs in the view model's scope, which outlives the activity that a turn of the screen
 * destroys. The activity is held strongly only while a ceremony is on screen; one that finds it gone
 * (the screen turned before the sheet opened) answers [PasskeyOutcome.Failed] and the person taps again.
 */
class CredentialManagerPasskeyClient(
    activity: Activity,
) : PasskeyClient {
    private val activityRef = WeakReference<Activity>(activity)

    // The application context is enough to find the providers; only the sheet needs the activity.
    private val credentials = CredentialManager.create(activity.applicationContext)

    override suspend fun authenticate(publicKeyJson: String): PasskeyOutcome =
        try {
            val host = activityRef.get() ?: return PasskeyOutcome.Failed
            val request = GetCredentialRequest(listOf(GetPublicKeyCredentialOption(requestJson = publicKeyJson)))
            when (val credential = credentials.getCredential(host, request).credential) {
                is PublicKeyCredential -> PasskeyOutcome.Answered(credential.authenticationResponseJson)
                else -> PasskeyOutcome.Failed
            }
        } catch (error: GetCredentialException) {
            outcomeOf(error)
        } catch (_: IllegalArgumentException) {
            // Options the library refuses to build a request from.
            PasskeyOutcome.Failed
        }

    override suspend fun register(publicKeyJson: String): PasskeyOutcome =
        try {
            val host = activityRef.get() ?: return PasskeyOutcome.Failed
            val request = CreatePublicKeyCredentialRequest(requestJson = publicKeyJson)
            when (val response = credentials.createCredential(host, request)) {
                is CreatePublicKeyCredentialResponse -> PasskeyOutcome.Answered(response.registrationResponseJson)
                else -> PasskeyOutcome.Failed
            }
        } catch (error: CreateCredentialException) {
            outcomeOf(error)
        } catch (_: IllegalArgumentException) {
            PasskeyOutcome.Failed
        }

    companion object {
        /** A failed login ceremony as the outcome the screens know. */
        fun outcomeOf(error: GetCredentialException): PasskeyOutcome =
            when (error) {
                is GetCredentialCancellationException -> PasskeyOutcome.Cancelled
                is NoCredentialException -> PasskeyOutcome.NoPasskey
                is GetCredentialUnsupportedException,
                is GetCredentialProviderConfigurationException,
                -> PasskeyOutcome.Unsupported
                else -> PasskeyOutcome.Failed
            }

        /** A failed registration ceremony as the outcome the screens know. */
        fun outcomeOf(error: CreateCredentialException): PasskeyOutcome =
            when (error) {
                is CreateCredentialCancellationException -> PasskeyOutcome.Cancelled
                is CreateCredentialUnsupportedException,
                is CreateCredentialProviderConfigurationException,
                -> PasskeyOutcome.Unsupported
                // WebAuthn's answer to a credential in `excludeCredentials` that the device already has.
                is CreatePublicKeyCredentialDomException ->
                    if (error.domError is InvalidStateError) PasskeyOutcome.AlreadyRegistered else PasskeyOutcome.Failed
                else -> PasskeyOutcome.Failed
            }
    }
}
