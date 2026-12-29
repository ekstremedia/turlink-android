package no.turlink.app.recording.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import no.turlink.app.MainActivity
import no.turlink.app.R
import no.turlink.app.follow.FollowState
import no.turlink.app.follow.FollowText
import no.turlink.app.i18n.AppLocale
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.recording.Phase
import no.turlink.app.recording.RecorderState
import no.turlink.app.sync.SharePhase

/** The five notifications of the recording (map-screen R13 to R15), and the one of a live sharing that stopped by itself (D72). */
enum class NotificationKind {
    /** The ongoing one the foreground service needs, with Stop. */
    RECORDING,

    /** The same slot while paused: Continue and Stop. */
    PAUSED,

    /** "Still recording?" after 30 minutes without movement (R14). */
    STILL,

    /** The reminder after 30 minutes of pause (R13). */
    REMINDER,

    /** The one after a kill or a restart: tap to continue (R15). */
    RESUME,

    /** The walk is no longer shared, and not because the person said so (D72). */
    SHARE_ENDED,
}

/** What a notification button does. The service takes each as an intent action. */
enum class NotifyAction(
    val intentAction: String,
) {
    STOP("no.turlink.app.recording.STOP"),
    PAUSE("no.turlink.app.recording.PAUSE"),
    CONTINUE("no.turlink.app.recording.CONTINUE"),
    STILL_STOP("no.turlink.app.recording.STILL_STOP"),
    STILL_CONTINUE("no.turlink.app.recording.STILL_CONTINUE"),

    /** Opens the app on the finish dialog (the dialog, with its name field, is the app's). */
    FINISH("no.turlink.app.recording.FINISH"),

    /** Opens the app, which starts the service again where the walk stopped (R15); so the question after a long gap can be asked. */
    RESUME("no.turlink.app.recording.RESUME"),

    /** Opens the app on the map. */
    OPEN("no.turlink.app.recording.OPEN"),
    ;

    companion object {
        /** The button an intent action stands for, or null for the service's own START and RESTORE. */
        fun fromIntentAction(action: String?): NotifyAction? = entries.firstOrNull { it.intentAction == action }
    }
}

/** One button of a notification: what it does and the words on it. */
data class PlannedAction(
    val action: NotifyAction,
    @StringRes val label: Int,
)

/**
 * What a notification says, without any of Android: tested on the JVM and built by [RecordingNotifications.build]. **Only a time and
 * distances are ever in it** (the arguments): a notification is read on the lock screen and in the shade, so a place never goes
 * there, not a name, not a coordinate.
 */
data class NotificationPlan(
    val kind: NotificationKind,
    val channel: String,
    @StringRes val title: Int,
    @StringRes val text: Int,
    val textArgs: List<String>,
    val actions: List<PlannedAction>,
    val ongoing: Boolean,
    val titleArgs: List<String> = emptyList(),
    /** A short line beside the app's name: where the walk's live sharing stands. Null when nobody sees the walk. */
    @StringRes val line: Int? = null,
)

/** Builds the recording's notifications: channels, plans and the pending intents of their buttons. */
object RecordingNotifications {
    const val CHANNEL_RECORDING = "recording"
    const val CHANNEL_PROMPTS = "prompts"

    private const val ID_RECORDING = 4101
    private const val ID_STILL = 4102
    private const val ID_REMINDER = 4103
    private const val ID_RESUME = 4104
    private const val ID_SHARE = 4105

    /** The extra on the intent that opens the app from the Finish button: the finish dialog opens at once. */
    const val EXTRA_OPEN_FINISH = "no.turlink.app.extra.OPEN_FINISH"

    /** The extra on the intent of the "Resume" notification: the app opens and takes the walk up again where it stopped (R15). */
    const val EXTRA_RESUME = "no.turlink.app.extra.RESUME"

    fun id(kind: NotificationKind): Int =
        when (kind) {
            NotificationKind.RECORDING, NotificationKind.PAUSED -> ID_RECORDING
            NotificationKind.STILL -> ID_STILL
            NotificationKind.REMINDER -> ID_REMINDER
            NotificationKind.RESUME -> ID_RESUME
            NotificationKind.SHARE_ENDED -> ID_SHARE
        }

    /** What a sharing in [phase] writes on the recording's notification: it is never said to be off while it may not be. */
    @StringRes
    fun sharingLine(phase: SharePhase): Int? =
        when (phase) {
            SharePhase.OFF -> null
            SharePhase.SHARING -> R.string.map_live_sharing
            SharePhase.STARTING, SharePhase.UNVERIFIED -> R.string.map_live_unverified
            SharePhase.STOPPING -> R.string.map_live_stopping
        }

    fun plan(
        kind: NotificationKind,
        time: String,
        distance: String,
        sharing: SharePhase = SharePhase.OFF,
        /** How it stands with the route that is followed meanwhile (R27); null without one. */
        route: FollowText.Said? = null,
    ): NotificationPlan =
        when (kind) {
            NotificationKind.RECORDING, NotificationKind.PAUSED -> walkPlan(kind, listOf(time, distance), sharing, route)
            NotificationKind.STILL ->
                NotificationPlan(
                    kind,
                    CHANNEL_PROMPTS,
                    R.string.map_still_title,
                    R.string.map_still_body,
                    emptyList(),
                    listOf(
                        PlannedAction(NotifyAction.STILL_STOP, R.string.map_still_stop),
                        PlannedAction(NotifyAction.STILL_CONTINUE, R.string.map_still_continue),
                    ),
                    ongoing = false,
                )
            NotificationKind.REMINDER ->
                NotificationPlan(
                    kind,
                    CHANNEL_PROMPTS,
                    R.string.map_paused_title,
                    R.string.map_paused_body,
                    emptyList(),
                    listOf(
                        PlannedAction(NotifyAction.CONTINUE, R.string.map_paused_continue),
                        PlannedAction(NotifyAction.FINISH, R.string.map_paused_finish),
                    ),
                    ongoing = false,
                )
            NotificationKind.RESUME ->
                NotificationPlan(
                    kind,
                    CHANNEL_PROMPTS,
                    R.string.map_resume_notify_title,
                    R.string.map_resume_notify_body,
                    emptyList(),
                    listOf(PlannedAction(NotifyAction.RESUME, R.string.map_resume_notify_action)),
                    ongoing = false,
                )
            NotificationKind.SHARE_ENDED ->
                NotificationPlan(
                    kind,
                    CHANNEL_PROMPTS,
                    R.string.map_notify_share_ended_title,
                    R.string.map_notify_share_ended_text,
                    emptyList(),
                    emptyList(),
                    ongoing = false,
                )
        }

    /** The ongoing one. With a [route] followed too, one's own [numbers] are its title, the route stands under them, and Stop is in the app (D90). */
    private fun walkPlan(
        kind: NotificationKind,
        numbers: List<String>,
        sharing: SharePhase,
        route: FollowText.Said?,
    ): NotificationPlan {
        val paused = kind == NotificationKind.PAUSED
        val pauses =
            if (paused) {
                PlannedAction(NotifyAction.CONTINUE, R.string.map_pause_continue)
            } else {
                PlannedAction(NotifyAction.PAUSE, R.string.map_pause_pause)
            }
        val alone =
            NotificationPlan(
                kind,
                CHANNEL_RECORDING,
                if (paused) R.string.map_status_paused else R.string.map_notify_recording_title,
                R.string.map_notify_recording_text,
                numbers,
                listOf(pauses, PlannedAction(NotifyAction.STOP, R.string.map_notify_stop)),
                ongoing = true,
                line = sharingLine(sharing),
            )
        if (route == null) return alone
        return alone.copy(
            title = if (paused) R.string.map_notify_paused_title else R.string.map_notify_recording_text,
            titleArgs = numbers,
            text = route.words,
            textArgs = route.args,
            actions = listOf(pauses, PlannedAction(NotifyAction.OPEN, R.string.map_notify_open)),
        )
    }

    /**
     * The one notification of a walk as it stands at [nowMs], and null without a walk. **The follow service is in the foreground with this
     * same one while a walk is recorded** (D90), so that there are not two that say the same outing.
     */
    fun ongoing(
        context: Context,
        state: RecorderState,
        nowMs: Long,
        sharing: SharePhase,
        following: FollowState?,
    ): Notification? {
        val walk = state.walk ?: return null
        val kind =
            when (state.phase) {
                Phase.PAUSED -> NotificationKind.PAUSED
                Phase.RESUME -> NotificationKind.RESUME
                else -> NotificationKind.RECORDING
            }
        val style = NumbersFormat.style(AppLocale.of(context).tag)
        val time = NumbersFormat.runningTime(walk.runningMs(nowMs))
        val route = following?.let { FollowText.of(it, walking = true, style) }
        return build(context, plan(kind, time, NumbersFormat.distanceKm(state.distanceM, style), sharing, route))
    }

    /** Makes the two channels (idempotent): the recording's is silent, the prompts' are heard. Names follow the app's language. */
    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val words = AppLocale.words(context)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_RECORDING,
                words.getString(R.string.map_notify_channel_recording),
                NotificationManager.IMPORTANCE_LOW,
            ).apply { setShowBadge(false) },
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_PROMPTS,
                words.getString(R.string.map_notify_channel_prompts),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply { setShowBadge(false) },
        )
    }

    fun build(
        context: Context,
        plan: NotificationPlan,
    ): Notification {
        val words = AppLocale.words(context)
        val builder =
            NotificationCompat
                .Builder(context, plan.channel)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(words.getString(plan.title, *plan.titleArgs.toTypedArray()))
                .setContentText(words.getString(plan.text, *plan.textArgs.toTypedArray()))
                .setOngoing(plan.ongoing)
                .setOnlyAlertOnce(true)
                .setCategory(if (plan.ongoing) NotificationCompat.CATEGORY_SERVICE else NotificationCompat.CATEGORY_STATUS)
                // The lock screen shows that there is a notification, not what it says.
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setContentIntent(
                    openApp(
                        context,
                        finish = false,
                        resume = plan.kind == NotificationKind.RESUME,
                        requestCode = requestCode(plan.kind, Slot.CONTENT),
                    ),
                ).setAutoCancel(!plan.ongoing)
        plan.line?.let { builder.setSubText(words.getString(it)) }
        plan.actions.forEach { planned ->
            builder.addAction(0, words.getString(planned.label), pending(context, plan.kind, planned.action))
        }
        return builder.build()
    }

    /** Where on a notification a pending intent sits: its tap, or one of its buttons. */
    enum class Slot { CONTENT, ACTION }

    /**
     * The request code of a pending intent: one for each notification, place and button, so that two of them never count as the same
     * intent (`FLAG_UPDATE_CURRENT` would then overwrite one's extras with the other's: the Resume tap lost its request to the
     * recording notification's refresh).
     */
    fun requestCode(
        kind: NotificationKind,
        slot: Slot,
        action: NotifyAction? = null,
    ): Int = (kind.ordinal * slotCount + slot.ordinal) * actionCount + (action?.ordinal ?: 0)

    /**
     * The app, brought to the front: the walk's map (and the finish dialog or the walk's resumption when asked for). A request carries
     * the app's private secret and a launch id used once ([LaunchGate]): `MainActivity` is exported and believes nothing else.
     */
    private fun openApp(
        context: Context,
        finish: Boolean,
        resume: Boolean,
        requestCode: Int,
    ): PendingIntent {
        val intent =
            Intent(context, MainActivity::class.java)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_OPEN_FINISH, finish)
                .putExtra(EXTRA_RESUME, resume)
        if (finish || resume) {
            val (secret, id) = LaunchGate.of(context).mint()
            intent.putExtra(LaunchGate.EXTRA_SECRET, secret).putExtra(LaunchGate.EXTRA_ID, id)
        }
        return PendingIntent.getActivity(context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun pending(
        context: Context,
        kind: NotificationKind,
        action: NotifyAction,
    ): PendingIntent {
        val code = requestCode(kind, Slot.ACTION, action)
        return when (action) {
            // These two open the app: the dialog is the app's, and a walk resumed after a long gap asks its question there. The
            // app, in the foreground, then starts the service (a service may not be started from the background, R15).
            NotifyAction.FINISH -> openApp(context, finish = true, resume = false, requestCode = code)
            NotifyAction.RESUME -> openApp(context, finish = false, resume = true, requestCode = code)
            NotifyAction.OPEN -> openApp(context, finish = false, resume = false, requestCode = code)
            else ->
                PendingIntent.getService(
                    context,
                    code,
                    RecordingService.intent(context, action),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
        }
    }

    private val slotCount = Slot.entries.size
    private val actionCount = NotifyAction.entries.size
}
