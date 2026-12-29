package no.turlink.app.account

import no.turlink.app.recording.Owner

/**
 * What the upload learns about the login that the account's own screens must act on (D14, D15): the upload has no right to
 * sign anyone out, because [AccountViewModel] is the one writer of the login on disk, so it says what happened and the view
 * model does it. `RecordingGraph.syncEvents` carries the upload's events; `sync.forwardVerdicts` turns them into these calls.
 */
interface UploadVerdicts {
    /** A request with this account's token was answered with a plain `401`: the login is over, and the person signs in again. */
    fun uploadRefused(owner: Owner)

    /** A request with this account's token was answered `api.error.account_deleted`: the account is gone, and so is its data here. */
    fun uploadSawAccountDeleted(owner: Owner)
}
