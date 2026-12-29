package no.turlink.app.sync

import kotlinx.coroutines.flow.Flow
import no.turlink.app.account.UploadVerdicts

/**
 * Hands the upload's two verdicts on the login to the account's view model (D14: a refused token signs out, a deleted account
 * erases and signs out; D15: the view model is the one writer of the login). The other events are notes for 9b's screens and do not
 * concern the account. Never returns while [events] lives: collect it in the screen's scope (`TurLinkApp`).
 */
suspend fun forwardVerdicts(
    events: Flow<SyncEvent>,
    verdicts: UploadVerdicts,
) {
    events.collect { event ->
        when (event) {
            is SyncEvent.SignInNeeded -> verdicts.uploadRefused(event.owner)
            is SyncEvent.AccountDeleted -> verdicts.uploadSawAccountDeleted(event.owner)
            is SyncEvent.KeptAsNew, is SyncEvent.Failed, is SyncEvent.Gone, is SyncEvent.Finished -> Unit
        }
    }
}
