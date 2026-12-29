package no.turlink.app.radar

import android.graphics.Bitmap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** What the film cuts, holds and draws (map-screen R54). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RadarFilmTest {
    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)

    private class Drawn(
        val part: Part,
        val of: String,
        val colour: Int,
    )

    private val drawn = mutableListOf<Drawn>()
    private val asked = mutableListOf<String>()
    private val held = HashMap<String, CompletableDeferred<Unit>>()
    private val skies = hashMapOf("a" to Sky.LIGHT, "b" to Sky.HEAVY, "c" to Sky.DRY)

    /** What is held of a picture where it is not whole. */
    private val files = HashMap<String, ByteArray>()
    private val film =
        RadarFilm(
            scope,
            source = { url ->
                asked += url
                held[url]?.await()
                skies[url]?.let { sky -> RadarPicture.of(files[url] ?: radarPng(40, 40) { _, _ -> sky }) }
            },
            draw = { image, part, picture -> drawn += Drawn(part, picture.url, image.getPixel(0, 0)) },
            working = dispatcher,
        )
    private val a = RadarTime(1, "a")
    private val b = RadarTime(2, "b")
    private val here = Part(10, 10, 4, 4)
    private val around = Part(8, 8, 8, 8)

    private fun aim(
        view: Part = here,
        cut: Part = around,
    ) {
        film.aim(view, cut)
        scope.runCurrent()
    }

    private fun show(
        from: RadarTime,
        to: RadarTime = from,
        share: Float = 0f,
    ) {
        film.show(RadarFrame(from, to, share))
        scope.runCurrent()
    }

    @After
    fun tidy() = scope.cancel()

    @Test
    fun `a picture is drawn over the part that is cut, and a small move needs nothing new`() {
        aim()
        show(a)
        assertEquals(listOf(around to "a"), drawn.map { it.part to it.of })
        assertEquals(Sky.LIGHT.colour ushr 24, drawn.last().colour ushr 24)
        aim(Part(12, 12, 4, 4), Part(10, 10, 8, 8))
        assertEquals(1, drawn.size)
        assertEquals(1, asked.size)
    }

    @Test
    fun `the picture spoken of is the one there is most of`() {
        aim()
        show(a, b, 0.4f)
        show(a, b, 0.6f)
        assertEquals(listOf("a", "b"), drawn.map { it.of })
    }

    @Test
    fun `while a new part is cut the old one stays`() {
        aim()
        show(a)
        held["a"] = CompletableDeferred()
        val far = Part(28, 28, 8, 8)
        aim(Part(30, 30, 4, 4), far)
        film.again()
        scope.runCurrent()
        assertEquals(around, drawn.last().part)
        held.remove("a")!!.complete(Unit)
        scope.runCurrent()
        assertEquals(far, drawn.last().part)
    }

    @Test
    fun `the hour is cut ahead, and a picture that cannot be had is not among those that are here`() {
        aim()
        show(a)
        skies.remove("c")
        val ahead = scope.async { film.ahead(listOf("c", "b", "a"), round = true) }
        scope.runCurrent()
        assertEquals(listOf("b", "a"), ahead.getCompleted())
        asked.clear()
        show(b)
        assertTrue(asked.isEmpty())
        assertEquals("b", drawn.last().of)
        // Let go of, and cut again when it is wanted.
        film.keep(listOf("b"))
        show(a)
        assertEquals(listOf("a"), asked)
    }

    @Test
    fun `cleared, nothing that was on its way is drawn`() {
        aim()
        held["a"] = CompletableDeferred()
        show(a)
        film.clear()
        held.getValue("a").complete(Unit)
        scope.runCurrent()
        assertTrue(drawn.isEmpty())
        aim()
        show(b)
        assertEquals(listOf("b"), drawn.map { it.of })
    }

    @Test
    fun `it paints in the one image while the size is the same`() {
        val images = HashSet<Int>()
        val other =
            RadarFilm(
                scope,
                { RadarPicture.of(radarPng(40, 40) { _, _ -> Sky.LIGHT }) },
                { image: Bitmap, _, _ -> images += System.identityHashCode(image) },
                dispatcher,
            )
        other.aim(here, around)
        for (step in 0..9) {
            other.show(RadarFrame(a, b, step / 10f))
            scope.runCurrent()
        }
        assertEquals(1, images.size)
        assertFalse(images.isEmpty())
    }

    private val far = Part(20, 20, 4, 4)
    private val farAround = Part(18, 18, 8, 8)

    /** The hour is cut for a round, as Play has it. */
    private fun round(vararg urls: String) {
        scope.async { film.ahead(urls.toList(), round = true) }
        scope.runCurrent()
    }

    @Test
    fun `a round goes on through a new part, which waits for all of the hour`() {
        aim()
        show(a)
        round("a", "b")
        held["b"] = CompletableDeferred()
        aim(far, farAround)
        assertEquals(around, drawn.last().part)
        held.getValue("b").complete(Unit)
        scope.runCurrent()
        assertEquals(farAround, drawn.last().part)
    }

    @Test
    fun `with the round over a new part waits for nothing but what is on show`() {
        aim()
        show(a)
        round("a", "b")
        held["b"] = CompletableDeferred()
        aim(far, farAround)
        assertEquals(around, drawn.last().part)
        film.settle()
        scope.runCurrent()
        assertEquals("it was held back by the hour, and is no more", farAround, drawn.last().part)

        aim()
        assertEquals("nor is the next held back at all", around, drawn.last().part)
    }

    @Test
    fun `one of the hour that cannot be had any more does not keep the new part away`() {
        aim()
        show(a)
        round("a", "b")
        held["b"] = CompletableDeferred()
        aim(far, farAround)
        skies -= "b"
        held.getValue("b").complete(Unit)
        scope.runCurrent()
        assertEquals(farAround, drawn.last().part)
    }

    @Test
    fun `while the hour is fetched the map may move`() {
        aim()
        show(a)
        held["b"] = CompletableDeferred()
        round("a", "b")
        aim(far, farAround)
        assertEquals(farAround, drawn.last().part)
    }

    @Test
    fun `a picture that is broken further down is left out of the hour, and not tried at every step`() {
        aim()
        show(a)
        // Its head and palette are whole, and its rows are not.
        val png = radarPng(40, 40) { _, _ -> Sky.HEAVY }
        val rows = png.toString(Charsets.ISO_8859_1).indexOf("IDAT") + 4
        files["b"] = png.also { it.fill(-1, rows, rows + 3) }
        val here = scope.async { film.ahead(listOf("a", "b"), round = true) }
        scope.runCurrent()
        assertEquals(listOf("a"), here.getCompleted())
        val before = asked.size
        repeat(5) { show(a, b, 0.2f) }
        assertEquals(before, asked.size)
        assertEquals("a", drawn.last().of)
    }

    @Test
    fun `a step that comes while the last is painted is skipped, and the newest is not`() {
        aim()
        show(a, b, 0f)
        val before = drawn.size
        // No turn is given between them.
        for (n in 1..9) film.show(RadarFrame(a, b, n / 10f))
        scope.runCurrent()
        assertEquals(before + 2, drawn.size)
        assertEquals("b", drawn.last().of)
    }

    @Test
    fun `cleared and shown again at once, it is drawn anew`() {
        aim()
        show(a)
        film.clear()
        film.aim(here, around)
        film.show(RadarFrame(b, b, 0f))
        scope.runCurrent()
        assertEquals("b", drawn.last().of)
    }
}
