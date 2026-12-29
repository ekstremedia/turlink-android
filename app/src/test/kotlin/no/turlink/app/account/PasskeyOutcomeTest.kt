package no.turlink.app.account

import androidx.credentials.exceptions.CreateCredentialCancellationException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.CreateCredentialInterruptedException
import androidx.credentials.exceptions.CreateCredentialProviderConfigurationException
import androidx.credentials.exceptions.CreateCredentialUnknownException
import androidx.credentials.exceptions.CreateCredentialUnsupportedException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialInterruptedException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.GetCredentialUnknownException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import androidx.credentials.exceptions.domerrors.InvalidStateError
import androidx.credentials.exceptions.domerrors.NotAllowedError
import androidx.credentials.exceptions.domerrors.SecurityError
import androidx.credentials.exceptions.publickeycredential.CreatePublicKeyCredentialDomException
import androidx.credentials.exceptions.publickeycredential.GetPublicKeyCredentialDomException
import org.junit.Assert.assertEquals
import org.junit.Test

/** How Credential Manager's failures become the outcomes the screens know. */
class PasskeyOutcomeTest {
    @Test
    fun `a login ceremony's failures`() {
        fun outcome(error: GetCredentialException) = CredentialManagerPasskeyClient.outcomeOf(error)

        assertEquals(PasskeyOutcome.Cancelled, outcome(GetCredentialCancellationException()))
        assertEquals(PasskeyOutcome.NoPasskey, outcome(NoCredentialException()))
        assertEquals(PasskeyOutcome.Unsupported, outcome(GetCredentialUnsupportedException()))
        assertEquals(PasskeyOutcome.Unsupported, outcome(GetCredentialProviderConfigurationException()))
        assertEquals(PasskeyOutcome.Failed, outcome(GetCredentialInterruptedException()))
        assertEquals(PasskeyOutcome.Failed, outcome(GetCredentialUnknownException()))
        // What a build the site does not vouch for gets: the app is not in assetlinks.json.
        assertEquals(PasskeyOutcome.Failed, outcome(GetPublicKeyCredentialDomException(SecurityError())))
    }

    @Test
    fun `a registration ceremony's failures`() {
        fun outcome(error: CreateCredentialException) = CredentialManagerPasskeyClient.outcomeOf(error)

        assertEquals(PasskeyOutcome.Cancelled, outcome(CreateCredentialCancellationException()))
        assertEquals(PasskeyOutcome.Unsupported, outcome(CreateCredentialUnsupportedException()))
        assertEquals(PasskeyOutcome.Unsupported, outcome(CreateCredentialProviderConfigurationException()))
        assertEquals(PasskeyOutcome.Failed, outcome(CreateCredentialInterruptedException()))
        assertEquals(PasskeyOutcome.Failed, outcome(CreateCredentialUnknownException()))
        // The device already holds a credential the server listed in excludeCredentials.
        assertEquals(
            PasskeyOutcome.AlreadyRegistered,
            outcome(CreatePublicKeyCredentialDomException(InvalidStateError())),
        )
        assertEquals(PasskeyOutcome.Failed, outcome(CreatePublicKeyCredentialDomException(NotAllowedError())))
    }
}
