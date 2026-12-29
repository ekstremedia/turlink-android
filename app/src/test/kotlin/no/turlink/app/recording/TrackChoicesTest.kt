package no.turlink.app.recording

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Which of the person's own trips are on the map (D48): the rule, and that a choice is kept for its own account and no other. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TrackChoicesTest {
    private val preferences =
        ApplicationProvider.getApplicationContext<Context>().getSharedPreferences(PreferencesTrackChoices.PREFS_NAME, Context.MODE_PRIVATE)

    private fun kept() = PreferencesTrackChoices(preferences)

    @Test
    fun `a trip nobody chose for does what all do, and a choice stands against it`() {
        val some = TrackVisibility(all = false, choices = mapOf("a" to true))
        assertTrue(some.shows("a"))
        assertFalse(some.shows("b"))
        assertTrue(some.any)
        assertFalse(TrackVisibility(all = false, choices = mapOf("a" to false)).any)
        assertFalse(TrackVisibility(all = true, choices = mapOf("a" to false)).shows("a"))
    }

    @Test
    fun `a choice is there at the next start, for the account that made it`() {
        kept().choose("a1", "x", true)
        kept().choose("a1", "y", false)
        kept().choose(Owners.GUEST, "x", false)
        assertEquals(mapOf("a1" to mapOf("x" to true, "y" to false), Owners.GUEST to mapOf("x" to false)), kept().choices.value)
    }

    @Test
    fun `show all, or a deleted account, leaves nothing of its own and all of the others'`() {
        val store = kept()
        store.choose("a1", "x", true)
        store.choose("a2", "z", false)
        store.forget("a1")
        assertEquals(mapOf("a2" to mapOf("z" to false)), kept().choices.value)
        store.forgetTrip("a2", "z")
        assertTrue(preferences.all.isEmpty())
    }

    @Test
    fun `what is not a choice is left out`() {
        preferences
            .edit()
            .putString("a1", "x")
            .putStringSet("a2", setOf("x", "+y"))
            .commit()
        assertEquals(mapOf("a2" to mapOf("y" to true)), kept().choices.value)
    }
}
