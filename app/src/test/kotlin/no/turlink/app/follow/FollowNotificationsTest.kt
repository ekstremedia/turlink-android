package no.turlink.app.follow

import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import no.turlink.app.R
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.trips.FollowAim
import no.turlink.app.trips.Guide
import no.turlink.app.trips.LonLatPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The notifications of following (R27): an ongoing one on a quiet channel and the alerts on theirs. **They say a distance and
 * nothing else**: not the route's name, not a coordinate; a notification is read on the lock screen and in the shade.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FollowNotificationsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val away = FollowText.Said(R.string.map_follow_from_route, "85 m", points = true)

    @Test
    fun `the ongoing notification is quiet, ongoing, with Stop, and has how far the route is and nothing else`() {
        val plan = FollowNotifications.plan(FollowNoteKind.ONGOING, away)
        assertEquals(FollowNotifications.CHANNEL_FOLLOW, plan.channel)
        assertTrue(plan.ongoing)
        assertEquals(listOf("85 m"), plan.textArgs)
        assertTrue(plan.stopButton)
        assertEquals(R.string.map_follow_from_route, plan.text)
        assertTrue(context.getString(plan.text, *plan.textArgs.toTypedArray()).contains("85 m"))
    }

    @Test
    fun `having left the route is on the alerts channel and can be swiped away`() {
        val off = FollowNotifications.plan(FollowNoteKind.OFF_ROUTE, away)
        assertEquals(FollowNotifications.CHANNEL_ALERTS, off.channel)
        assertFalse(off.ongoing)
        assertFalse(off.stopButton)
    }

    @Test
    fun `each kind has its own id, so that an alert never replaces the ongoing one`() {
        val ids = FollowNoteKind.entries.map { FollowNotifications.id(it) }
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun `the channels carry their names in the language of the app, the ongoing one silent and the alerts heard`() {
        FollowNotifications.ensureChannels(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        val quiet = manager.getNotificationChannel(FollowNotifications.CHANNEL_FOLLOW)
        val alerts = manager.getNotificationChannel(FollowNotifications.CHANNEL_ALERTS)
        assertNotNull(quiet)
        assertNotNull(alerts)
        assertEquals(context.getString(R.string.map_follow_notify_channel), quiet.name.toString())
        assertEquals(context.getString(R.string.map_follow_notify_channel_alerts), alerts.name.toString())
        assertTrue(quiet.importance < alerts.importance)
    }

    @Test
    fun `a built notification is private on the lock screen and its text holds no name and no coordinate`() {
        val plan = FollowNotifications.plan(FollowNoteKind.ONGOING, away)
        val notification = FollowNotifications.build(context, plan)
        assertEquals(NotificationCompat.VISIBILITY_PRIVATE, notification.visibility)
        val extras = notification.extras
        val shown = listOfNotNull(extras.getCharSequence("android.title"), extras.getCharSequence("android.text")).joinToString(" ")
        assertTrue(shown, shown.contains("85 m"))
        // Nothing a route could be recognised by: a degree sign, a decimal coordinate pair or the name of a trip.
        assertFalse(shown, Regex("\\d+[.,]\\d{4,}").containsMatchIn(shown))
        assertFalse(shown.contains("Fjelltur"))
        assertNotEquals(0, notification.actions?.size ?: 0)
    }

    @Test
    fun `a failure is an alert that can be swiped away, with the text of the toast, and has an id of its own`() {
        val plan = FollowNotifications.plan(FollowNoteKind.FAILED, away)
        assertEquals(FollowNotifications.CHANNEL_ALERTS, plan.channel)
        assertFalse(plan.ongoing)
        assertFalse(plan.stopButton)
        assertEquals(R.string.map_follow_failed, plan.text)
        assertEquals(
            FollowNoteKind.entries.size,
            FollowNoteKind.entries
                .map { FollowNotifications.id(it) }
                .toSet()
                .size,
        )
    }

    private val style = NumbersFormat.style("en")
    private val route = FollowState("t1", "Fjelltur", emptyList(), OneWay(1000.0))
    private val on = Whereabouts(4.0, LonLatPoint(10.0, 60.0), off = false, Along(200.0, toStartM = 200.0, toEndM = 800.0))

    private fun FollowState.said(walking: Boolean = false) = FollowText.of(this, walking, style)

    private fun aimed(
        goal: Guide.Goal,
        closed: Boolean = false,
    ) = route
        .copy(
            way = OneWay(1000.0, closed),
            seen = on,
            aim = FollowAim(goal, tell = true),
            toGoal = Guide.ToGoal(640.0, 840.0, 60.0, 10.0, forwards = true, reached = false),
        ).said()

    @Test
    fun `it waits before the first position, says when there is none any more, and claims no distance then`() {
        assertEquals(FollowText.Said(R.string.map_status_waiting), route.said())
        assertEquals(FollowText.Said(R.string.map_follow_no_position), route.copy(seen = on, lost = true).said())
        assertEquals(FollowText.Said(R.string.map_follow_on_route), route.copy(seen = on).said())
    }

    @Test
    fun `off the route it is how far away it is, to it for whoever has not begun to walk`() {
        val off = route.copy(seen = on.copy(awayM = 85.2, off = true))
        assertEquals(FollowText.Said(R.string.map_follow_to_route, "85\u00a0m", points = true), off.said())
        assertEquals(FollowText.Said(R.string.map_follow_from_route, "85\u00a0m", points = true), off.said(walking = true))
    }

    @Test
    fun `on the way to a goal it is how far that is, by its name`() {
        assertEquals(FollowText.Said(R.string.map_follow_to_start, "640\u00a0m", toGoal = true), aimed(Guide.Goal.Start))
        assertEquals(R.string.map_follow_to_end, aimed(Guide.Goal.End).words)
        assertEquals("a round trip has one place for both", R.string.map_follow_to_start, aimed(Guide.Goal.End, closed = true).words)
        assertEquals(R.string.map_follow_to_goal, aimed(Guide.Goal.At(840.0)).words)
    }

    @Test
    fun `a distance has steps no finer than one can walk by`() {
        assertEquals("0\u00a0m", FollowText.way(-1.0, style))
        assertEquals("85\u00a0m", FollowText.way(85.4, style))
        assertEquals("100\u00a0m", FollowText.way(99.6, style))
        assertEquals("640\u00a0m", FollowText.way(643.0, style))
        assertEquals("1.0\u00a0km", FollowText.way(996.0, style))
        assertEquals("2.4\u00a0km", FollowText.way(2449.6, style))
    }
}
