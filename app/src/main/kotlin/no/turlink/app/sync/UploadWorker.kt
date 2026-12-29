package no.turlink.app.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import no.turlink.app.recording.DeviceSettings
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.recording.UploadMode
import no.turlink.app.recording.UploadNetwork
import java.util.concurrent.TimeUnit

/**
 * One round of the upload, run by the system when the phone has a network the person allows (decision 25, R11): what drains the
 * queue when a walk was recorded offline, ended while uploading was off, or left behind by a kill. While a walk is being recorded the
 * foreground service's own beat sends it every 15 seconds; this is the net under that.
 *
 * It does exactly what the service's round does ([Uploader.tick], the same rules, the same lock, so the two never send a batch
 * twice at once) and then says whether to come back: a pause after a failure, or a Stop of a live sharing that has no `204` yet,
 * is `retry` (the system's own backoff, 15 seconds more each time), and anything else, a sent queue, a stop for a sign-in,
 * nothing to do, is `success`: a new sign-in or a new walk asks for the next one ([UploadScheduler.kick]).
 */
class UploadWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val graph = RecordingGraph.get(applicationContext)
        val uploader = graph.uploader
        // A trip whose delete the last process did not live to do goes first, so that this round tells the server.
        // With no room for that, the rest of the round is still made.
        graph.owed.settle()
        runCatching { graph.finishDiscards() }
        uploader.tick()
        // Another round (the service's) may have held the lock and finished meanwhile: ask the state, not the round.
        val owed = uploader.state.value.status == SyncState.Status.WAITING || graph.sharing.owesStop()
        return if (owed) Result.retry() else Result.success()
    }
}

/** Asks the system for rounds of [UploadWorker]. */
object UploadScheduler {
    private const val ONCE_ANY = "turlink-upload-any"
    private const val ONCE_WIFI = "turlink-upload-wifi"
    private const val PERIODIC = "turlink-upload-periodic"
    private const val STOP = "turlink-upload-stop"

    /**
     * The wait after a `retry` grows by this much each time: the contract's first step (R11). Linear, since the system's doubling goes
     * on to five hours, and a walk would then wait as long after the network is good again as it had been failing.
     */
    private const val RETRY_BACKOFF_S = 15L

    /** The safety net's period: the shortest the system allows. */
    private const val PERIOD_MINUTES = 15L

    private fun constraints(network: UploadNetwork) =
        Constraints
            .Builder()
            .setRequiredNetworkType(if (network == UploadNetwork.WIFI) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .build()

    /**
     * Asks for one round as soon as the network allows, which is at once when it does now, and again when it comes back if it does
     * not. Asking while one is waiting or running adds nothing: the one that is there will do. The two networks have a name each,
     * and the one the person left is cancelled, so changing "Wi-Fi only" does not leave a stale constraint behind.
     */
    fun kick(
        context: Context,
        network: UploadNetwork,
    ) {
        val manager = WorkManager.getInstance(context.applicationContext)
        val (use, drop) = if (network == UploadNetwork.WIFI) ONCE_WIFI to ONCE_ANY else ONCE_ANY to ONCE_WIFI
        manager.cancelUniqueWork(drop)
        manager.enqueueUniqueWork(
            use,
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<UploadWorker>()
                .setConstraints(constraints(network))
                .setBackoffCriteria(BackoffPolicy.LINEAR, RETRY_BACKOFF_S, TimeUnit.SECONDS)
                .build(),
        )
    }

    /**
     * A round for a Stop of a live sharing: on **any** network, also with "Wi-Fi only", for a Stop sends no position (the round
     * itself holds the upload to the person's network). Asking while one is waiting or running adds nothing.
     */
    fun kickStop(context: Context) {
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            STOP,
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<UploadWorker>()
                .setConstraints(constraints(UploadNetwork.ANY))
                .setBackoffCriteria(BackoffPolicy.LINEAR, RETRY_BACKOFF_S, TimeUnit.SECONDS)
                .build(),
        )
    }

    /**
     * Whether the periodic safety net has anything to do: unless uploading is off ([UploadMode.NEVER]), where the only things a
     * round can send are a discard's delete and a Stop of a live sharing. A device in that mode with nothing to tell the server is
     * not woken every quarter of an hour.
     */
    fun drains(
        mode: UploadMode,
        owed: Boolean,
    ): Boolean = mode != UploadMode.NEVER || owed

    /**
     * Brings the safety net in line with the person's choice and what is waiting: [keepDraining] when [drains], cancelled when not.
     * Call it when the upload mode or the network changes and when a discard is written down (a discard in "never" mode needs a
     * round, once); [kick] is the one-time round that follows a discard.
     */
    fun apply(
        context: Context,
        settings: DeviceSettings,
        owed: Boolean,
    ) {
        if (drains(settings.upload, owed)) {
            keepDraining(context, settings.network)
        } else {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(PERIODIC)
        }
    }

    /** The safety net: a round every quarter of an hour at the least, for a queue nothing else asked about. Idempotent. */
    fun keepDraining(
        context: Context,
        network: UploadNetwork,
    ) {
        WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
            PERIODIC,
            // Replaced, not kept: the constraint follows the person's choice of network.
            ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<UploadWorker>(PERIOD_MINUTES, TimeUnit.MINUTES)
                .setConstraints(constraints(network))
                .setBackoffCriteria(BackoffPolicy.LINEAR, RETRY_BACKOFF_S, TimeUnit.SECONDS)
                .build(),
        )
    }

    /** Stops asking: "Remove everything" and a sign-out leave nothing to send. */
    fun cancelAll(context: Context) {
        val manager = WorkManager.getInstance(context.applicationContext)
        listOf(ONCE_ANY, ONCE_WIFI, PERIODIC, STOP).forEach(manager::cancelUniqueWork)
    }
}
