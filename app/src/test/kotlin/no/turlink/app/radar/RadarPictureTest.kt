package no.turlink.app.radar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

/** The reader of the server's pictures (R54): every way a PNG packs a row, and nothing made of a file that is not one of ours. */
class RadarPictureTest {
    /** Something else in each pixel, so that a row or a column that is off by one is seen. */
    private fun sky(
        x: Int,
        y: Int,
    ) = Sky.entries[(x * 7 + y * 3 + x * y) % 6]

    private fun read(
        png: ByteArray,
        part: Part,
    ): List<List<Int>> {
        val rows = mutableListOf<List<Int>>()
        RadarPicture.of(png)!!.rows(part) { y, numbers ->
            assertEquals(rows.size, y)
            rows += numbers.map { it.toInt() }
        }
        return rows
    }

    private fun expected(part: Part) =
        (part.y until part.y + part.height).map { y -> (part.x until part.x + part.width).map { x -> sky(x, y).ordinal } }

    @Test
    fun `every way of packing a row gives the pixels that were packed`() {
        val part = Part(3, 2, 9, 12)
        for (filter in 0..4) {
            assertEquals("filter $filter", expected(part), read(radarPng(17, 15, filter = { filter }, pixel = ::sky), part))
        }
        assertEquals(expected(part), read(radarPng(17, 15, filter = { it % 5 }, pixel = ::sky), part))
        assertEquals("eight bits a pixel", expected(part), read(radarPng(17, 15, depth = 8, filter = { it % 5 }, pixel = ::sky), part))
    }

    @Test
    fun `the colours and the size are the file's own`() {
        val picture = RadarPicture.of(radarPng(17, 15, pixel = ::sky))!!
        assertEquals(17 to 15, picture.width to picture.height)
        assertEquals(Sky.entries.map { it.colour }, Sky.entries.map { picture.colour(it.ordinal) })
        assertEquals("a number that the palette does not have is not known, and never dry", 1, picture.colour(9) ushr 24)
    }

    @Test
    fun `a file that is not one of ours is no picture, and one that breaks off is an error and not dry`() {
        val png = radarPng(17, 15, pixel = ::sky)
        assertNull(RadarPicture.of(ByteArray(0)))
        assertNull(RadarPicture.of("<html>not a picture at all</html>".toByteArray()))
        assertNull("half a file", RadarPicture.of(png.copyOf(60)))
        // Red, green and blue in place of a palette, and interlaced: neither is what the server makes.
        assertNull(RadarPicture.of(png.copyOf().also { it[25] = 2 }))
        assertNull(RadarPicture.of(png.copyOf().also { it[28] = 1 }))
        // Higher than its pixels say: 23 is the last byte of the height.
        val taller = RadarPicture.of(png.copyOf().also { it[23] = 40 })
        assertNotNull(taller)
        assertThrows(IOException::class.java) { taller!!.rows(Part(0, 0, 17, 40)) { _, _ -> } }
    }
}
