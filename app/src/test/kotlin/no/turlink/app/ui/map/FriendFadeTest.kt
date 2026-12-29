package no.turlink.app.ui.map

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import no.turlink.app.recording.LatLon
import no.turlink.app.social.LiveState
import no.turlink.app.social.LiveWalk
import no.turlink.app.social.liveWalk
import no.turlink.app.ui.theme.Motion
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Friends' dots and the trail easing in and out on the map (R43; `docs/map-screen.md`, "As built on Android (friends' live
 * walks)", D70), with made-up places: how long what is withdrawn stays, and what goes with no fade.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FriendFadeTest {
    private val length = Motion.SMALL_MS.toLong()
    private val fade = FriendFade()
    private val here = LatLon(61.63, 8.30)
    private val line = "a made-up line"

    private fun dot(
        source: String,
        stale: Boolean = false,
    ) = FriendDot(source, here, stale)

    private fun shown(
        vararg sources: String,
        trailOf: String? = null,
        strong: Boolean = false,
    ) = FriendsShown(
        dots = sources.map { dot(it) },
        trail = if (trailOf == null) "" else line,
        trailOf = trailOf,
        strong = strong,
    )

    private fun aim(
        next: FriendsShown,
        at: Long,
        cut: Int = 0,
        ms: Long = length,
    ) = fade.aim(next, cut, at, ms)

    private fun levels(at: Long) = fade.frame(at).dots.associate { it.dot.source to it.level }

    @Test
    fun `a dot and a trail ease in over the app's small length`() {
        aim(shown("a", trailOf = "a"), at = 0)
        assertEquals(mapOf("a" to 0f), levels(0))
        val half = fade.frame(length / 2)
        assertEquals(Motion.Ease.transform(0.5f), half.dots.single().level, 0.001f)
        assertEquals(Motion.Ease.transform(0.5f), half.trail!!.level, 0.001f)
        assertFalse(half.dots.single().leaving)
        assertTrue(fade.moving(length / 2))
        assertEquals(mapOf("a" to 1f), levels(length))
        assertEquals(1f, fade.frame(length).trail!!.level)
        assertFalse(fade.moving(length))
    }

    @Test
    fun `what is withdrawn fades, cannot be pressed, and is gone after one length`() {
        aim(shown("a", "b", trailOf = "a"), at = 0)
        aim(shown("b"), at = 1_000)
        val going = fade.frame(1_000 + length / 2)
        val a = going.dots.first { it.dot.source == "a" }
        assertTrue(a.leaving)
        assertTrue(a.level > 0f && a.level < 1f)
        assertTrue(going.trail!!.level < 1f)
        val gone = fade.frame(1_000 + length)
        assertEquals(listOf("b"), gone.dots.map { it.dot.source })
        assertNull(gone.trail)
    }

    @Test
    fun `later news does not give what is on its way out more time`() {
        aim(shown("a", "b", trailOf = "a"), at = 0)
        aim(shown("b"), at = 1_000)
        aim(shown("b", "c"), at = 1_000 + length - 20)
        val frame = fade.frame(1_000 + length)
        assertEquals(listOf("b", "c"), frame.dots.map { it.dot.source })
        assertNull(frame.trail)
    }

    @Test
    fun `one that comes back half-way turns round from where it is`() {
        aim(shown("a"), at = 0)
        aim(shown(), at = 1_000)
        val left = levels(1_000 + length / 2).getValue("a")
        aim(shown("a"), at = 1_000 + length / 2)
        assertEquals(left, levels(1_000 + length / 2).getValue("a"), 0.001f)
        assertEquals(mapOf("a" to 1f), levels(1_000 + length / 2 + length))
    }

    @Test
    fun `when everything has to go it goes with no fade, also what was already fading`() {
        aim(shown("a", "b", trailOf = "a"), at = 0)
        aim(shown("b"), at = 1_000)
        aim(shown(), at = 1_010, cut = 1)
        assertEquals(FriendFrame(), fade.frame(1_010))
        assertFalse(fade.moving(1_010))
    }

    @Test
    fun `what is shown after a cut eases in from nothing`() {
        aim(shown("a"), at = 0)
        // The collector saw neither the cut nor the empty map between: the walk was read anew meanwhile.
        aim(shown("a"), at = 1_000, cut = 1)
        assertEquals(mapOf("a" to 0f), levels(1_000))
    }

    @Test
    fun `with animations off everything comes and goes at once`() {
        aim(shown("a", trailOf = "a"), at = 0, ms = 0)
        assertEquals(mapOf("a" to 1f), levels(0))
        assertFalse(fade.moving(0))
        aim(shown(), at = 1, ms = 0)
        assertEquals(FriendFrame(), fade.frame(1))
    }

    @Test
    fun `the fade follows the phone's animator scale and is never longer than R43's`() {
        assertEquals(0, friendFadeMs(0f))
        assertEquals(length / 2, friendFadeMs(0.5f))
        assertEquals(length, friendFadeMs(1f))
        assertEquals(length, friendFadeMs(10f))
        assertEquals(length, friendFadeMs(null))
    }

    @Test
    fun `the same walk's trail is drawn anew at once, another's eases in`() {
        aim(shown("a", "b", trailOf = "a"), at = 0)
        val cut = "the same walk's line, with its end cut off"
        aim(shown("a", "b", trailOf = "a").copy(trail = cut), at = 1_000)
        assertEquals(FadedTrail(cut, level = 1f, strength = 0f), fade.frame(1_000).trail)
        aim(shown("a", "b", trailOf = "b"), at = 2_000)
        assertEquals(0f, fade.frame(2_000).trail!!.level)
    }

    @Test
    fun `opening a card eases the trail stronger`() {
        aim(shown("a", trailOf = "a"), at = 0)
        aim(shown("a", trailOf = "a", strong = true), at = 1_000)
        val half = fade.frame(1_000 + length / 2).trail!!
        assertEquals(1f, half.level)
        assertTrue(half.strength > 0f && half.strength < 1f)
        assertEquals(1f, fade.frame(1_000 + length).trail!!.strength)
    }

    @Test
    fun `a style made anew gets what is there, and nothing of what was leaving`() {
        aim(shown("a", "b", trailOf = "a"), at = 0)
        aim(shown("b"), at = 1_000)
        fade.settle()
        assertEquals(FriendFrame(listOf(FadedDot(dot("b"), 1f, leaving = false)), null), fade.frame(1_001))
    }

    @Test
    fun `the map is told how far each dot has come, and which one is not to be pressed`() {
        val features =
            JSONObject(FriendLayers.dotsOf(listOf(FadedDot(dot("a"), 1f, leaving = false), FadedDot(dot("b"), 0.5f, leaving = true))))
                .getJSONArray("features")
        val there = features.getJSONObject(0).getJSONObject("properties")
        assertEquals(1.0, there.getDouble("level"), 0.001)
        assertEquals(1.0, there.getDouble("size"), 0.001)
        assertFalse(there.has("leaving"))
        val going = features.getJSONObject(1).getJSONObject("properties")
        assertEquals(0.5, going.getDouble("level"), 0.001)
        assertEquals(0.75, going.getDouble("size"), 0.001)
        assertTrue(going.getBoolean("leaving"))
        assertEquals(0, JSONObject(FriendLayers.dotsOf(emptyList())).getJSONArray("features").length())
    }

    private fun walking(vararg walks: LiveWalk) = LiveState(walks = walks.toList())

    private val walk =
        no.turlink.app.social.LiveJson
            .walk(liveWalk(), askedMs = 0)!!

    @Test
    fun `drawing goes on to the end of a fade and then rests`() =
        runTest {
            val states = MutableStateFlow(walking(walk))
            val drawn = mutableListOf<FriendFrame>()
            backgroundScope.launch { fade.drive(states, { length }, { testScheduler.currentTime }) { drawn += it } }
            advanceTimeBy(1_000)
            assertEquals(
                1f,
                drawn
                    .last()
                    .dots
                    .single()
                    .level,
            )
            val resting = drawn.size
            advanceTimeBy(1_000)
            assertEquals(resting, drawn.size)

            states.value = walking()
            advanceTimeBy(length + 16)
            runCurrent()
            assertEquals(FriendFrame(), drawn.last())
            assertTrue("it fades and does not only go", drawn.drop(resting).any { it.dots.singleOrNull()?.leaving == true })
        }

    @Test
    fun `a fade broken off by news that everything goes draws nothing more`() =
        runTest {
            val states = MutableStateFlow(walking(walk))
            val drawn = mutableListOf<FriendFrame>()
            val drawing = launch { fade.drive(states, { length }, { testScheduler.currentTime }) { drawn += it } }
            advanceTimeBy(1_000)
            states.value = walking()
            advanceTimeBy(48)
            states.value = LiveState(cuts = 1)
            runCurrent()
            assertEquals(FriendFrame(), drawn.last())
            drawing.cancelAndJoin()
        }
}
