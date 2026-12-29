package no.turlink.app.radar

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which of the hour's pictures is on show (map-screen R54), on virtual time with a frame each 10 ms. */
@OptIn(ExperimentalCoroutinesApi::class)
class RadarPlayerTest {
    private val scope = TestScope(StandardTestDispatcher())
    private var still = false
    private val gone = HashSet<String>()
    private var gate: CompletableDeferred<Unit>? = null
    private val frames = mutableListOf<RadarFrame>()
    private var kept: List<String> = emptyList()
    private var told: RadarPlaying? = null
    private var lost = 0

    /** The film holds a new part back until the whole hour is cut for it. */
    private var rounds = false

    private val film =
        object : RadarReel {
            override fun show(wanted: RadarFrame) {
                frames += wanted
            }

            override suspend fun ahead(
                urls: List<String>,
                round: Boolean,
            ): List<String> {
                rounds = round
                gate?.await()
                return urls - gone
            }

            override fun settle() {
                rounds = false
            }

            override fun keep(urls: List<String>) {
                rounds = false
                kept = urls
            }
        }

    private val player =
        RadarPlayer(
            scope,
            film,
            frame = {
                delay(FRAME_MS)
                scope.testScheduler.currentTime * 1_000_000
            },
            still = { still },
            tell = { told = it },
            lost = { lost++ },
        )

    private fun time(n: Int) = RadarTime(n * 5 * MINUTE, "p$n")

    private fun hour(vararg n: Int) = n.map(::time)

    private fun after(ms: Long) {
        scope.advanceTimeBy(ms)
        scope.runCurrent()
    }

    private val now get() = told!!.picture.url

    /** The pictures that were most on show, one after the other. */
    private fun passed() =
        frames
            .map {
                if (it.share <
                    0.5f
                ) {
                    it.from.url
                } else {
                    it.to.url
                }
            }.fold(listOf<String>()) { all, one -> if (all.lastOrNull() == one) all else all + one }

    @After
    fun tidy() = scope.cancel()

    @Test
    fun `the newest shows at once, played once it goes through the hour and rests there`() {
        player.list(hour(1, 2, 3))
        assertEquals("p3", now)
        player.play(once = true)
        scope.runCurrent()
        assertTrue(told!!.playing)
        after(4_000)
        assertEquals(listOf("p3", "p1", "p2", "p3"), passed())
        assertFalse(told!!.playing)
        assertEquals(listOf("p3"), kept)
        val drawn = frames.size
        after(10_000)
        assertEquals(drawn, frames.size)
    }

    @Test
    fun `asked for it goes round until it is paused, and stays at the picture there is most of`() {
        player.list(hour(1, 2, 3))
        player.play()
        after(12_000)
        assertTrue(passed().count { it == "p1" } > 3)
        // The handle glides between two pictures.
        assertTrue(frames.any { it.share in 0.3f..0.7f })
        while (now != "p2") after(FRAME_MS)
        player.pause()
        after(5_000)
        assertEquals("p2", now)
        assertEquals(time(2).at, told!!.at)
        assertFalse(told!!.playing)
        // One that was picked stays when a newer comes.
        player.list(hour(2, 3, 4))
        after(1_000)
        assertEquals("p2", now)
    }

    @Test
    fun `the newest rests a second before the next round`() {
        player.list(hour(1, 2))
        player.play()
        val rests = mutableListOf<Long>()
        var since = -1L
        repeat(1_000) {
            after(FRAME_MS)
            val resting = frames.last().let { it.share == 1f && it.to.url == "p2" }
            if (resting && since < 0) since = scope.testScheduler.currentTime
            if (!resting && since >= 0) {
                rests += scope.testScheduler.currentTime - since
                since = -1
            }
        }
        assertTrue(rests.isNotEmpty())
        rests.forEach { assertTrue("$it ms", it in RadarPlayer.REST_MS..RadarPlayer.REST_MS + 5 * FRAME_MS) }
    }

    @Test
    fun `a picture that cannot be had is a hole in the hour`() {
        gone += "p2"
        player.list(hour(1, 2, 3))
        player.play(once = true)
        after(5_000)
        assertEquals(listOf("p3", "p1", "p3"), passed())
        assertEquals(0, lost)
    }

    @Test
    fun `with nothing to play it rests, and says so only to who asked`() {
        gone += listOf("p1", "p2")
        player.list(hour(1, 2, 3))
        player.play(once = true)
        after(1_000)
        assertEquals(0, lost)
        player.play()
        after(1_000)
        assertEquals(1, lost)
        assertEquals("p3", now)
        assertFalse(told!!.playing)
    }

    @Test
    fun `a newer list joins at the next round, and else the newest goes over into the newer`() {
        player.list(hour(1, 2))
        player.play()
        after(100)
        player.list(hour(2, 3))
        after(100)
        assertEquals(time(1).at to time(2).at, told!!.from to told!!.to)
        after(5_000)
        assertEquals(time(2).at to time(3).at, told!!.from to told!!.to)

        player.rest()
        frames.clear()
        player.list(hour(3, 4))
        after(1_000)
        assertEquals("p3" to "p4", frames.first().let { it.from.url to it.to.url })
        assertEquals("p4", now)
        assertEquals(listOf("p4"), kept)
    }

    @Test
    fun `the handle finds the first picture past a hole, the way it was moved`() {
        player.list(hour(1, 2, 5, 6))
        player.pick(time(4).at)
        scope.runCurrent()
        // Back from the newest: the hole is passed downwards.
        assertEquals("p2", now)
        player.pick(time(3).at)
        scope.runCurrent()
        assertEquals("p5", now)
        player.pick(time(6).at)
        scope.runCurrent()
        // The newest is held by nobody.
        player.list(hour(2, 5, 6, 7))
        after(1_000)
        assertEquals("p7", now)
    }

    @Test
    fun `one that was picked and cannot be had gives way to the newest`() {
        gate = CompletableDeferred()
        gone += "p1"
        player.list(hour(1, 2, 3))
        player.pick(time(1).at)
        scope.runCurrent()
        assertTrue(told!!.fetching)
        gate!!.complete(Unit)
        scope.runCurrent()
        assertEquals("p3", now)
        assertEquals(1, lost)
        assertFalse(told!!.fetching)
    }

    @Test
    fun `with the animations removed one takes the other's place at once, and stands longer`() {
        still = true
        player.list(hour(1, 2, 3))
        player.play(once = true)
        after(5_000)
        assertTrue(frames.all { it.share == 0f || it.share == 1f })
        assertEquals(listOf("p3", "p1", "p2", "p3"), passed())
    }

    @Test
    fun `stopped, nothing goes on`() {
        player.list(hour(1, 2, 3))
        player.play()
        after(500)
        player.stop()
        val drawn = frames.size
        after(5_000)
        assertEquals(drawn, frames.size)
        player.play()
        after(500)
        assertEquals(drawn, frames.size)
    }

    private companion object {
        const val FRAME_MS = 10L
    }

    @Test
    fun `the film waits for the hour in a round alone, not at a pause nor for one that is picked`() {
        player.list(hour(1, 2, 3))
        player.play()
        after(400)
        assertTrue(rounds)
        player.pause()
        assertFalse(rounds)
        player.play()
        after(400)
        player.pick(time(1).at)
        after(100)
        assertFalse(rounds)
        player.play(once = true)
        after(400)
        assertTrue(rounds)
        after(4_000)
        assertFalse(rounds)
    }

    @Test
    fun `the handle takes the list that waited, and a later one is not thrown away for it`() {
        player.list(hour(1, 2, 3))
        player.play()
        after(400)
        player.list(hour(2, 3, 4))
        player.pick(time(3).at)
        after(100)
        assertEquals(time(4).at, told!!.to)
        // Gone out of the hour: its oldest.
        player.pick(time(1).at)
        after(100)
        assertEquals("p2", now)
        player.list(hour(3, 4, 5))
        player.play()
        after(6_000)
        assertEquals(time(5).at, told!!.to)
        assertTrue("p5" in passed())
    }

    @Test
    fun `once a newer picture has come in, it alone is on show`() {
        player.list(hour(1, 2))
        player.list(hour(2, 3))
        after(1_000)
        assertEquals(RadarFrame(time(3), time(3), 0f), frames.last())
    }
}
