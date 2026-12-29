package no.turlink.app.ui.social

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import no.turlink.app.trips.ServerTrack
import no.turlink.app.ui.map.shareViewLink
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
import java.time.Duration

/**
 * What the share sheet does with a link's address: the system's share dialog gets it as plain text and nothing touches the clipboard;
 * the clipboard is used by Copy alone and marks what it holds as sensitive. And the shape of a track that the shared page draws.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LinkActionsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val url = "https://turlink.no/t/ExampleCode0000000000x"

    private fun clipboard() = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    /** The text now on the clipboard, or null. */
    private fun heldText(): String? {
        val clip = clipboard().primaryClip ?: return null
        return clip.getItemAt(0).text?.toString()
    }

    @Test
    fun `sharing opens the system's chooser with the address as plain text and leaves the clipboard alone`() {
        clipboard().clearPrimaryClip()
        assertTrue(LinkActions.send(context, url, "Share"))
        val started = shadowOf(context as android.app.Application).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, started.action)
        val inner = started.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        assertNotNull(inner)
        assertEquals(Intent.ACTION_SEND, inner?.action)
        assertEquals("text/plain", inner?.type)
        assertEquals(url, inner?.getStringExtra(Intent.EXTRA_TEXT))
        assertFalse("sharing is not copying", clipboard().hasPrimaryClip())
    }

    @Test
    fun `a map centre copied when sharing is unavailable is sensitive and expires too`() {
        val withoutChooser =
            object : ContextWrapper(context) {
                override fun startActivity(intent: Intent) = throw ActivityNotFoundException()
            }
        val view = "https://example.test/map#10/0/0"
        var note: String? = null
        shareViewLink(withoutChooser, view, "Map") { _, _, tag -> note = tag }
        assertEquals("map-note-share-copied", note)
        assertEquals(view, heldText())
        assertTrue(clipboard().primaryClipDescription?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(LinkActions.CLEAR_AFTER_MS + 1))
        assertFalse(clipboard().hasPrimaryClip())
    }

    @Test
    fun `copying puts the address on the clipboard, marked sensitive`() {
        assertTrue(LinkActions.copy(context, url, "Link"))
        val clip = clipboard().primaryClip
        assertEquals(url, clip?.getItemAt(0)?.text?.toString())
        assertTrue(clip?.description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)
    }

    @Test
    @Config(sdk = [30])
    fun `the clip is marked sensitive on older systems too, by the extra's name`() {
        assertTrue(LinkActions.copy(context, url, "Link"))
        val extras = clipboard().primaryClip?.description?.extras
        assertTrue(extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true)
    }

    @Test
    fun `the copied address leaves the clipboard a minute later if it is still ours`() {
        assertTrue(LinkActions.copy(context, url, "Link"))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(LinkActions.CLEAR_AFTER_MS - 1))
        assertEquals("not yet", url, heldText())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2))
        assertFalse("gone", clipboard().hasPrimaryClip())
    }

    @Test
    fun `something the person copied after the address is never cleared`() {
        assertTrue(LinkActions.copy(context, url, "Link"))
        clipboard().setPrimaryClip(ClipData.newPlainText("other", "a shopping list"))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(LinkActions.CLEAR_AFTER_MS + 1))
        assertEquals("a shopping list", heldText())
    }

    @Test
    fun `a second copy starts the minute again, and the first copy's timer does not clear it early`() {
        assertTrue(LinkActions.copy(context, url, "Link"))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(40_000))
        assertTrue(LinkActions.copy(context, url, "Link"))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(40_000))
        assertTrue("80 s after the first, 40 s after the second", clipboard().hasPrimaryClip())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(21_000))
        assertFalse(clipboard().hasPrimaryClip())
    }

    @Test
    fun `a track is cut into segments at its starts`() {
        val track = ServerTrack(listOf(0.0, 1.0, 2.0, 3.0, 4.0), listOf(0.0, 0.0, 1.0, 1.0, 2.0), emptyList(), listOf(0, 2, 3))
        val segments = segmentsOf(track)
        assertEquals(listOf(2, 1, 2), segments.map { it.size })
        assertEquals(2.0, segments[1][0].lon, 0.0)
    }

    @Test
    fun `a track with no starts is one segment and one with fewer than two points is none`() {
        assertEquals(1, segmentsOf(ServerTrack(listOf(0.0, 1.0), listOf(0.0, 1.0), emptyList(), emptyList())).size)
        assertTrue(segmentsOf(ServerTrack(listOf(0.0), listOf(0.0), emptyList(), emptyList())).isEmpty())
        assertNull(segmentsOf(ServerTrack(emptyList(), emptyList(), emptyList(), emptyList())).firstOrNull())
    }
}
