package no.turlink.app.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * What a recording's service does at each of its beats, every five seconds, for the upload (R11) and for live sharing (D72).
 *
 * The round has a job of its own: older walks can take minutes to send, and the beats of the sharing, which renew it within the minute,
 * are not to wait for that. A round stands back for them ([Uploader.exclusive]).
 */
class SyncBeat(
    private val scope: CoroutineScope,
    private val uploader: Uploader,
    private val sharing: LiveSharing,
) {
    private var round: Job? = null

    /** One beat; with [upload] a round is due as well. Returns when the sharing has had its turn. */
    suspend fun beat(upload: Boolean) {
        // Started here and now, so that the points of this beat go before the renewal that names them.
        if (upload && round?.isActive != true) {
            round = scope.launch(start = CoroutineStart.UNDISPATCHED) { runCatching { uploader.tick() } }
        }
        sharing.beat()
    }
}
