package no.turlink.app.radar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** How a part of a picture is cut and painted (map-screen R54): what is made smaller, and what two pictures give together. */
class RadarCutTest {
    private fun picture(
        width: Int,
        height: Int,
        pixel: (Int, Int) -> Sky,
    ) = RadarPicture.of(radarPng(width, height, pixel = pixel))!!

    private fun painted(
        from: RadarCut,
        to: RadarCut = from,
        share: Float = 0f,
    ) = IntArray(from.width * from.height).also { RadarPainter().paint(from, to, share, it) }

    /** Precipitation in its own colour, and nothing for all else. */
    private fun drawn(sky: Sky): Int = if (sky in listOf(Sky.LIGHT, Sky.MODERATE, Sky.HEAVY)) inMemory(sky.colour) else 0

    /** `0xAARRGGBB` as a bitmap has it in memory. */
    private fun inMemory(colour: Int): Int {
        val opacity = colour ushr 24

        fun part(shift: Int) = Math.round((colour ushr shift and 255) * opacity / 255f)
        return (opacity shl 24) or (part(0) shl 16) or (part(8) shl 8) or part(16)
    }

    @Test
    fun `a part that is small enough is cut as it is`() {
        val of = picture(8, 6) { x, y -> Sky.entries[(x + y) % Sky.entries.size] }
        val cut = of.cut(Part(2, 1, 5, 4))
        assertEquals(5 to 4, cut.width to cut.height)
        val expected = (1..4).flatMap { y -> (2..6).map { x -> drawn(Sky.entries[(x + y) % Sky.entries.size]) } }
        assertEquals(expected, painted(cut).toList())
    }

    @Test
    fun `the whole country is never more than the ceiling, and a shower of one pixel is still there`() {
        val at = listOf(3 to 5, 700 to 1200, 1525 to 1873)
        val of = picture(1526, 1874) { x, y -> if (x to y in at) Sky.HEAVY else Sky.DRY }
        val cut = of.cut(Part(0, 0, 1526, 1874))
        assertTrue("${cut.width} x ${cut.height}", cut.width * cut.height in 740_000..MOST_DRAWN)
        assertEquals(3, painted(cut).count { it == inMemory(Sky.HEAVY.colour) })
        assertEquals(3, painted(cut).count { it != 0 })
    }

    @Test
    fun `of the pixels that become one the strongest is kept`() {
        // Twice as wide and high as may be drawn: four pixels to each.
        val (wide, high) = 2000 to 1500

        fun one(vararg four: Sky): Int {
            val cut = picture(wide, high) { x, y -> four[(y % 2) * 2 + x % 2] }.cut(Part(0, 0, wide, high))
            assertEquals(1000 to 750, cut.width to cut.height)
            return painted(cut).toSet().single()
        }
        assertEquals(inMemory(Sky.HEAVY.colour), one(Sky.MODERATE, Sky.LIGHT, Sky.UNSEEN, Sky.HEAVY))
        assertEquals(inMemory(Sky.MODERATE.colour), one(Sky.LIGHT, Sky.MODERATE, Sky.DRY, Sky.LIGHT))
        assertEquals(inMemory(Sky.LIGHT.colour), one(Sky.UNSEEN, Sky.DRY, Sky.LIGHT, Sky.UNKNOWN))
        assertEquals(0, one(Sky.DRY, Sky.DRY, Sky.UNSEEN, Sky.UNKNOWN))
        assertEquals(0, one(Sky.DRY, Sky.DRY, Sky.DRY, Sky.DRY))
    }

    @Test
    fun `half way a colour that is in both stands still, and one that goes is half there`() {
        val from = picture(2, 1) { x, _ -> if (x == 0) Sky.HEAVY else Sky.LIGHT }.cut(Part(0, 0, 2, 1))
        val to = picture(2, 1) { x, _ -> if (x == 0) Sky.HEAVY else Sky.DRY }.cut(Part(0, 0, 2, 1))
        for (share in listOf(0f, 0.1f, 0.5f, 0.77f, 1f)) {
            val (still, going) = painted(from, to, share).toList()
            assertEquals(inMemory(Sky.HEAVY.colour), still)
            assertEquals(Math.round((Sky.LIGHT.colour ushr 24) * (1 - share)), going ushr 24)
        }
    }

    @Test
    fun `only precipitation is painted, and nothing where no radar sees or outside Norway`() {
        val cut = picture(6, 1) { x, _ -> Sky.entries[x] }.cut(Part(0, 0, 6, 1))
        val painted = painted(cut)
        Sky.entries.forEach { assertEquals(it.name, drawn(it), painted[it.ordinal]) }
    }

    @Test
    fun `the phone saves data only where the data costs something`() {
        assertTrue(DataSaver.saves(metered = true, status = 3))
        assertTrue(!DataSaver.saves(metered = false, status = 3))
        // Let through by the person, and off.
        assertTrue(!DataSaver.saves(metered = true, status = 2))
        assertTrue(!DataSaver.saves(metered = true, status = 1))
    }
}
