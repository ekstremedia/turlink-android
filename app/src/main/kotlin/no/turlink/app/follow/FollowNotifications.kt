package no.turlink.app.follow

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
import no.turlink.app.i18n.AppLocale
import no.turlink.app.recording.Numbers
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.trips.Guide
import kotlin.math.max

/** The notifications of following a route (R27). */
enum class FollowNoteKind {
    /** The ongoing one the foreground service needs: how it stands with the route. */
    ONGOING,

    /** Whoever asked to be told has left the route. */
    OFF_ROUTE,

    /** The route could not be followed (the system ended the service and refused its restart, or the position stopped). */
    FAILED,
}

/** How it stands with the route, as the bar and the notifications say it (R27). */
object FollowText {
    private const val KM = 1_000.0

    /** Under this a distance is in whole metres. */
    private const val NEAR_M = 100.0

    /**
     * How far it is to somewhere, while one walks: whole metres under 100, tens of them under a kilometre, and from there kilometres with one
     * decimal. Steps no finer than one can walk by, so that the number does not flicker.
     */
    fun way(
        metres: Double,
        style: NumbersFormat.Style,
    ): String {
        val step = if (metres < NEAR_M) 1.0 else 10.0
        val said = Numbers.wholeMetres(max(0.0, metres) / step) * step
        return if (said < KM) NumbersFormat.metres(said, style) else NumbersFormat.wayKm(metres, style)
    }

    /** The words, and the distance that goes in them. */
    data class Said(
        @StringRes val words: Int,
        val distance: String? = null,
        /** It is how far away the route is: an arrow points there. */
        val points: Boolean = false,
        /** It is how far a goal is along the route: that they are on it is said beside it. */
        val toGoal: Boolean = false,
    ) {
        val args: List<String> get() = listOfNotNull(distance)
    }

    /** "85 m from the route" for whoever records a [walking], and "85 m to the route" for one who has not begun. */
    fun of(
        state: FollowState,
        walking: Boolean,
        style: NumbersFormat.Style,
    ): Said {
        val seen = state.seen
        val goal = state.toGoal
        return when {
            state.lost -> Said(R.string.map_follow_no_position)
            seen == null -> Said(R.string.map_status_waiting)
            seen.off -> {
                val words = if (walking) R.string.map_follow_from_route else R.string.map_follow_to_route
                Said(words, way(seen.awayM, style), points = true)
            }
            goal != null -> {
                val words =
                    when {
                        state.aim.goal is Guide.Goal.At -> R.string.map_follow_to_goal
                        // Of a round trip the two ends are one place, and both are the way back to it.
                        state.aim.goal == Guide.Goal.End && state.way?.closed != true -> R.string.map_follow_to_end
                        else -> R.string.map_follow_to_start
                    }
                Said(words, way(goal.leftM, style), toGoal = true)
            }
            else -> Said(R.string.map_follow_on_route)
        }
    }
}

/**
 * What a notification of following says, without any of Android: tested on the JVM and built by [FollowNotifications.build].
 * **Only a distance is ever in it** (the text argument): a notification is read on the lock screen and in the shade, so a place never
 * goes there, not the route's name, not a coordinate.
 */
data class FollowPlan(
    val kind: FollowNoteKind,
    val channel: String,
    @StringRes val title: Int,
    @StringRes val text: Int,
    val textArgs: List<String>,
    val ongoing: Boolean,
    val stopButton: Boolean,
)

/** Builds the notifications of following: channels, plans and the pending intents. */
object FollowNotifications {
    const val CHANNEL_FOLLOW = "follow"
    const val CHANNEL_ALERTS = "follow-alerts"

    private const val ID_ONGOING = 4201
    private const val ID_OFF = 4202
    private const val ID_FAILED = 4204

    fun id(kind: FollowNoteKind): Int =
        when (kind) {
            FollowNoteKind.ONGOING -> ID_ONGOING
            FollowNoteKind.OFF_ROUTE -> ID_OFF
            FollowNoteKind.FAILED -> ID_FAILED
        }

    /** [said] is how it stands with the route. */
    fun plan(
        kind: FollowNoteKind,
        said: FollowText.Said,
    ): FollowPlan =
        when (kind) {
            FollowNoteKind.ONGOING ->
                FollowPlan(
                    kind,
                    CHANNEL_FOLLOW,
                    R.string.map_follow_notify_ongoing_title,
                    said.words,
                    said.args,
                    ongoing = true,
                    stopButton = true,
                )
            FollowNoteKind.OFF_ROUTE ->
                FollowPlan(
                    kind,
                    CHANNEL_ALERTS,
                    R.string.map_follow_notify_off_title,
                    said.words,
                    said.args,
                    ongoing = false,
                    stopButton = false,
                )
            FollowNoteKind.FAILED ->
                FollowPlan(
                    kind,
                    CHANNEL_ALERTS,
                    R.string.map_follow_notify_ongoing_title,
                    R.string.map_follow_failed,
                    emptyList(),
                    ongoing = false,
                    stopButton = false,
                )
        }

    /** Makes the two channels (idempotent): the ongoing one is silent, the alerts are heard. Names follow the app's language. */
    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val words = AppLocale.words(context)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_FOLLOW, words.getString(R.string.map_follow_notify_channel), NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) },
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ALERTS,
                words.getString(R.string.map_follow_notify_channel_alerts),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply { setShowBadge(false) },
        )
    }

    fun build(
        context: Context,
        plan: FollowPlan,
    ): Notification {
        val words = AppLocale.words(context)
        val text = words.getString(plan.text, *plan.textArgs.toTypedArray())
        val builder =
            NotificationCompat
                .Builder(context, plan.channel)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(words.getString(plan.title))
                .setContentText(text)
                .setOngoing(plan.ongoing)
                .setOnlyAlertOnce(true)
                .setCategory(if (plan.ongoing) NotificationCompat.CATEGORY_SERVICE else NotificationCompat.CATEGORY_STATUS)
                // The lock screen shows that there is a notification, not what it says.
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setContentIntent(openApp(context, FollowNotifications.id(plan.kind)))
                .setAutoCancel(!plan.ongoing)
        if (plan.stopButton) {
            builder.addAction(0, words.getString(R.string.map_follow_stop), stopIntent(context))
        }
        return builder.build()
    }

    private fun openApp(
        context: Context,
        requestCode: Int,
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun stopIntent(context: Context): PendingIntent =
        PendingIntent.getService(
            context,
            ID_ONGOING,
            Intent(context, FollowService::class.java)
                .setAction(FollowService.ACTION_STOP)
                .putExtra(FollowService.EXTRA_BY_PERSON, true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
}
