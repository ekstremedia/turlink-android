package no.turlink.app.recording.service

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import no.turlink.app.MainActivity
import no.turlink.app.R
import no.turlink.app.follow.FollowText
import no.turlink.app.sync.SharePhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * The recording's notifications (R13 to R15, decision 28): one ongoing notification with the actions each state needs, the three
 * questions of the recording, and the one "Resume" a killed walk leaves. **They show only time and distance**: a notification is
 * on the lock screen and in the shade, where a place must never be.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecordingNotificationsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun plan(kind: NotificationKind) = RecordingNotifications.plan(kind, time = "00:12:34", distance = "1,25 km")

    @Test
    fun `the recording notification is ongoing with Pause and Stop, and says only the time and the distance`() {
        val plan = plan(NotificationKind.RECORDING)
        assertEquals(listOf(NotifyAction.PAUSE, NotifyAction.STOP), plan.actions.map { it.action })
        assertTrue(plan.ongoing)
        assertEquals(RecordingNotifications.CHANNEL_RECORDING, plan.channel)
        assertEquals("00:12:34 · 1,25 km", context.getString(R.string.map_notify_recording_text, "00:12:34", "1,25 km"))
        assertEquals(listOf("00:12:34", "1,25 km"), plan.textArgs)
    }

    @Test
    fun `with a route followed the walk's own numbers come first, the route under them, and no name or place`() {
        val route = FollowText.Said(R.string.map_follow_from_route, "85 m", points = true)
        val plan = RecordingNotifications.plan(NotificationKind.RECORDING, "00:12:34", "1,25 km", route = route)
        assertEquals(listOf(NotifyAction.PAUSE, NotifyAction.OPEN), plan.actions.map { it.action })
        val built = RecordingNotifications.build(context, plan)
        assertEquals("00:12:34 · 1,25 km", built.extras.getCharSequence("android.title").toString())
        assertEquals(context.getString(R.string.map_follow_from_route, "85 m"), built.extras.getCharSequence("android.text").toString())
        val opens = shadowOf(built.actions[1].actionIntent).savedIntent
        assertEquals(MainActivity::class.java.name, opens.component?.className)
        assertFalse("nothing is asked of the app but the map", opens.getBooleanExtra(RecordingNotifications.EXTRA_OPEN_FINISH, false))
        assertTrue(plan.ongoing)

        val paused = RecordingNotifications.plan(NotificationKind.PAUSED, "00:12:34", "1,25 km", route = route)
        assertEquals(listOf(NotifyAction.CONTINUE, NotifyAction.OPEN), paused.actions.map { it.action })
        val title =
            RecordingNotifications
                .build(context, paused)
                .extras
                .getCharSequence("android.title")
                .toString()
        assertEquals("${context.getString(R.string.map_status_paused)} · 00:12:34 · 1,25 km", title)
    }

    @Test
    fun `a paused walk offers Continue and Stop, and is still ongoing so that the system keeps the service`() {
        val plan = plan(NotificationKind.PAUSED)
        assertEquals(listOf(NotifyAction.CONTINUE, NotifyAction.STOP), plan.actions.map { it.action })
        assertTrue(plan.ongoing)
    }

    @Test
    fun `Still recording asks on the prompts channel, with Stop and Continue, and can be swiped away`() {
        val plan = plan(NotificationKind.STILL)
        assertEquals(RecordingNotifications.CHANNEL_PROMPTS, plan.channel)
        assertEquals(listOf(NotifyAction.STILL_STOP, NotifyAction.STILL_CONTINUE), plan.actions.map { it.action })
        assertFalse(plan.ongoing)
    }

    @Test
    fun `the reminder of a long pause offers Continue and Finish, and the one after a kill offers Resume`() {
        assertEquals(listOf(NotifyAction.CONTINUE, NotifyAction.FINISH), plan(NotificationKind.REMINDER).actions.map { it.action })
        val resume = plan(NotificationKind.RESUME)
        assertEquals(listOf(NotifyAction.RESUME), resume.actions.map { it.action })
        assertEquals(RecordingNotifications.CHANNEL_PROMPTS, resume.channel)
        assertFalse(resume.ongoing)
    }

    @Test
    fun `each kind has its own id, so that one never replaces another`() {
        val ids = NotificationKind.entries.map { RecordingNotifications.id(it) }
        // The recording and the paused notification are one slot: the same service notification changes its text and actions.
        assertEquals(RecordingNotifications.id(NotificationKind.RECORDING), RecordingNotifications.id(NotificationKind.PAUSED))
        assertEquals(NotificationKind.entries.size - 1, ids.toSet().size)
    }

    @Test
    fun `two channels are made, with the names in the language of the app and no sound on the recording`() {
        RecordingNotifications.ensureChannels(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        val recording = manager.getNotificationChannel(RecordingNotifications.CHANNEL_RECORDING)
        val prompts = manager.getNotificationChannel(RecordingNotifications.CHANNEL_PROMPTS)
        assertNotNull(recording)
        assertNotNull(prompts)
        assertEquals(context.getString(R.string.map_notify_channel_recording), recording.name.toString())
        assertEquals(context.getString(R.string.map_notify_channel_prompts), prompts.name.toString())
        assertTrue("the ongoing notification is quiet", recording.importance <= NotificationManager.IMPORTANCE_LOW)
        assertTrue("a question is heard", prompts.importance >= NotificationManager.IMPORTANCE_DEFAULT)
    }

    @Test
    fun `a built notification carries the actions of its plan and is public-safe on the lock screen`() {
        RecordingNotifications.ensureChannels(context)
        val built = RecordingNotifications.build(context, plan(NotificationKind.PAUSED))
        assertEquals(2, built.actions.size)
        assertEquals(context.getString(R.string.map_pause_continue), built.actions[0].title.toString())
        assertEquals(context.getString(R.string.map_notify_stop), built.actions[1].title.toString())
        // Only time and distance may appear where a stranger can read: the shade shows the text, whatever the lock screen says.
        val text = built.extras.getCharSequence("android.text").toString()
        assertTrue(text, text.contains("00:12:34") && text.contains("1,25 km"))
        assertEquals(android.app.Notification.VISIBILITY_PRIVATE, built.visibility)
    }

    @Test
    fun `no two pending intents of the notifications share a request code`() {
        val codes =
            NotificationKind.entries.flatMap { kind ->
                listOf(RecordingNotifications.requestCode(kind, RecordingNotifications.Slot.CONTENT)) +
                    (plan(kind).actions + PlannedAction(NotifyAction.OPEN, R.string.map_notify_open)).map {
                        RecordingNotifications.requestCode(kind, RecordingNotifications.Slot.ACTION, it.action)
                    }
            }
        assertEquals("two intents would overwrite each other's extras", codes.size, codes.toSet().size)
    }

    @Test
    fun `the tap of the Resume notification keeps its request when the recording notification is rebuilt`() {
        RecordingNotifications.ensureChannels(context)
        val resume = RecordingNotifications.build(context, plan(NotificationKind.RESUME))
        // The recording notification is rebuilt every few seconds, with the same content intent but no request.
        RecordingNotifications.build(context, plan(NotificationKind.RECORDING))

        val intent = shadowOf(resume.contentIntent).savedIntent
        assertTrue(intent.getBooleanExtra(RecordingNotifications.EXTRA_RESUME, false))
        assertNotNull("a request carries the app's secret", intent.getStringExtra(LaunchGate.EXTRA_SECRET))
        assertNotNull(intent.getStringExtra(LaunchGate.EXTRA_ID))
    }

    @Test
    fun `the walk's notification says where its sharing stands, and says shared only when the server's answer covers it`() {
        RecordingNotifications.ensureChannels(context)

        fun line(
            kind: NotificationKind,
            phase: SharePhase,
        ) = RecordingNotifications
            .build(context, RecordingNotifications.plan(kind, "00:12:34", "1,25 km", phase))
            .extras
            .getCharSequence("android.subText")
            ?.toString()

        listOf(NotificationKind.RECORDING, NotificationKind.PAUSED).forEach { kind ->
            assertNull(line(kind, SharePhase.OFF))
            assertEquals(context.getString(R.string.map_live_sharing), line(kind, SharePhase.SHARING))
            assertEquals(context.getString(R.string.map_live_unverified), line(kind, SharePhase.UNVERIFIED))
            assertEquals(context.getString(R.string.map_live_unverified), line(kind, SharePhase.STARTING))
            assertEquals(context.getString(R.string.map_live_stopping), line(kind, SharePhase.STOPPING))
        }
    }

    @Test
    fun `a sharing that stopped by itself is told on the prompts channel, in its own slot`() {
        val ended = plan(NotificationKind.SHARE_ENDED)
        assertEquals(RecordingNotifications.CHANNEL_PROMPTS, ended.channel)
        assertEquals(R.string.map_notify_share_ended_title, ended.title)
        assertTrue(ended.actions.isEmpty())
        assertFalse(ended.ongoing)
        assertTrue(ended.textArgs.isEmpty())
    }

    @Test
    fun `the service and the notifications do not name a place, a fix or a coordinate`() {
        val forbidden =
            listOf("""\bLatLon\b""", """\bFix\b""", """\.lat\b""", """\.lon\b""", "latitude", "longitude", "WakeLock", "PowerManager")
                .map(::Regex)
        val offences =
            File("src/main/kotlin/no/turlink/app/recording/service")
                .walkTopDown()
                .filter { it.name in watched }
                .flatMap { file ->
                    // The doc comments say why; only code is checked.
                    val code = file.readLines().filterNot { isComment(it) }
                    code.flatMap { line ->
                        forbidden.filter { it.containsMatchIn(line) }.map { "${file.name}: ${it.pattern} in '${line.trim()}'" }
                    }
                }.toList()
        assertTrue(offences.joinToString("\n"), offences.isEmpty())
    }

    private val watched = setOf("RecordingNotifications.kt", "RecordingService.kt", "RecordingSession.kt", "BootReceiver.kt")

    private fun isComment(line: String): Boolean = line.trim().let { it.startsWith("*") || it.startsWith("/*") || it.startsWith("//") }
}
