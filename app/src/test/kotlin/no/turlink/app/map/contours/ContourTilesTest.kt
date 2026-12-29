package no.turlink.app.map.contours

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import no.turlink.app.map.MapRetry
import no.turlink.app.ui.map.MapDefaults
import no.turlink.app.ui.map.contourZooms
import no.turlink.app.ui.map.terrainOf
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.maplibre.android.style.sources.TileData
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPOutputStream
import kotlin.math.abs
import kotlin.math.sqrt

/** The contour lines made on the phone (R35): the archive, the lines, the vector tile and what is kept, on made-up ground. */
@OptIn(ExperimentalCoroutinesApi::class)
class ContourTilesTest {
    @get:Rule
    val files = TemporaryFolder()

    @Test
    fun `finds the terrain archive in the Outdoor style, and none in one without hillshade`() {
        val outdoor = """{"sources":{"terrain":{"type":"raster-dem","url":"pmtiles://http://example.test/tiles/terrain.pmtiles"}}}"""

        assertEquals("http://example.test/tiles/terrain.pmtiles", terrainOf(outdoor))
        assertNull(terrainOf("""{"sources":{"basemap":{"type":"vector"}}}"""))
        assertNull(terrainOf("""{"sources":{}}"""))
    }

    /**
     * MapLibre Native 13.8.0 loses a custom source's tile that is drawn at two zooms past the source's deepest: cancelling the one
     * takes the listener of the other with it, and the ground stays as coarse as the tile above. So the source is as deep as the map.
     */
    @Test
    fun `the source goes as deep as the map, so that no tile is ever stretched`() {
        assertEquals(10, contourZooms.first)
        assertEquals(MapDefaults.MAX_ZOOM.toInt(), contourZooms.last)
    }

    @Test
    fun `the deepest tile, a few terrain pixels wide, still has its lines`() =
        runBlocking {
            // 2 m higher for every row of the terrain's pixels: a 10 m line crosses some tile of four pixels.
            val contours =
                DemContours(
                    { Archive(mapOf((12 to (2048 to 1024)) to byteArrayOf(0))) },
                    heightsOf = { FloatArray(DemContours.TILE * DemContours.TILE) { it / DemContours.TILE * 2f } },
                    work = Dispatchers.Unconfined,
                )

            // Zoom 19 is 128 tiles across a zoom-12 tile; the row whose pixels 100 to 104 are 200 to 208 m.
            val tiles = (25..26).map { contours.tile(19, 2048 * 128 + 1, 1024 * 128 + it) }

            val levels = tiles.filter { it.isNotEmpty() }.flatMap { Vector.layer(it).features }.map { it.tags.getValue("ele") }
            assertTrue(levels.toString(), 200 in levels)
        }

    /** Ground that rises 2 m for every row of the terrain's pixels, read from [terrain]; MapLibre asks for one of its tiles. */
    private fun TestScope.slope(
        retry: MapRetry,
        terrain: suspend () -> RangeReader,
    ) = DemContours(
        terrain,
        heightsOf = { FloatArray(DemContours.TILE * DemContours.TILE) { it / DemContours.TILE * 2f } },
        work = StandardTestDispatcher(testScheduler),
        retry = retry,
    )

    private suspend fun DemContours.wanted() = (fetchTile(12, 2048, 1024) as TileData.Mvt).data

    private val ground = Archive(mapOf((11 to (1024 to 512)) to byteArrayOf(0)))

    @Test
    fun `lines whose terrain could not be read come when the network is back, without the map being moved`() =
        runTest {
            val retry = MapRetry().apply { seen(true) }
            var signal = false
            val contours =
                slope(retry) {
                    RangeReader {
                        at,
                        length,
                        ->
                        if (signal) ground.read(at, length) else throw IOException("no signal")
                    }
                }

            val tile = async { contours.wanted() }
            advanceTimeBy(30_000)
            assertFalse(tile.isCompleted)

            signal = true
            retry.networkBack()
            runCurrent()
            assertTrue(tile.await().isNotEmpty())
            assertEquals(30_000L, currentTime)
        }

    @Test
    fun `they come after a while too, for a phone that counted as connected all the time`() =
        runTest {
            val asked = mutableListOf<Long>()
            val contours =
                slope(MapRetry().apply { seen(true) }) {
                    asked += currentTime / 1000
                    if (asked.size < 5) throw IOException("the style that names the terrain did not come") else ground
                }

            assertTrue(contours.wanted().isNotEmpty())
            assertEquals(listOf(0L, 5L, 20L, 65L, 125L), asked)
        }

    @Test
    fun `an archive that is gone is opened once more, by the address the style has then`() =
        runTest {
            val editions = ArrayDeque(listOf(RangeReader { _, _ -> throw ArchiveGone("old") }, ground))
            val contours = slope(MapRetry().apply { seen(true) }) { editions.removeFirst() }

            assertTrue(contours.wanted().isNotEmpty())
            assertEquals("at once", 0L, currentTime)
        }

    @Test
    fun `an archive that the style still names though it is gone is not asked for over and over`() =
        runTest {
            var opened = 0
            val contours =
                slope(MapRetry().apply { seen(true) }) {
                    opened++
                    RangeReader { _, _ -> throw ArchiveGone("old") }
                }

            assertTrue(runCatching { contours.wanted() }.exceptionOrNull() is ArchiveGone)
            assertEquals(2, opened)
        }

    @Test
    fun `numbers tiles as PMTiles does`() {
        assertEquals(0L, PmtilesArchive.tileId(0, 0, 0))
        assertEquals(listOf(1L, 2L, 3L, 4L), listOf(0 to 0, 0 to 1, 1 to 1, 1 to 0).map { PmtilesArchive.tileId(1, it.first, it.second) })
        assertEquals(5L, PmtilesArchive.tileId(2, 0, 0))
        // The format's own example.
        assertEquals(19_078_479L, PmtilesArchive.tileId(12, 3423, 1763))
    }

    @Test
    fun `reads a tile through the root and a leaf directory, and knows what is not there`() =
        runBlocking {
            val archive = PmtilesArchive(Archive(mapOf((1 to (0 to 0)) to byteArrayOf(1), (3 to (2 to 5)) to byteArrayOf(2, 3))))

            assertArrayEquals(byteArrayOf(1), archive.tile(1, 0, 0))
            assertArrayEquals(byteArrayOf(2, 3), archive.tile(3, 2, 5))
            assertNull(archive.tile(3, 3, 5))
            assertNull("before the first tile", archive.tile(0, 0, 0))
            assertEquals(12, archive.maxZoom())
        }

    @Test(expected = IOException::class)
    fun `refuses what is not an archive`() {
        runBlocking { PmtilesArchive { _, length -> ByteArray(length) }.maxZoom() }
    }

    @Test
    fun `draws one line across a slope, where the height is crossed`() {
        // 10 m higher for every column: 25 m lies half way between the third and the fourth.
        val grid = grid(9) { col, _ -> col * 10f }

        val lines = Isolines.of(grid, 25)

        assertEquals(setOf(25, 50, 75), lines.keys)
        val line = lines.getValue(25).single()
        assertEquals("joined end to end, not a piece per cell", 9, line.size / 2)
        assertTrue((0 until line.size step 2).all { line[it] == 2.5f })
        assertEquals("a straight line needs its ends only", 4, Isolines.simplified(line, 0.01f).size)
    }

    @Test
    fun `closes a ring around a top, and leaves out ground without a height`() {
        val top = grid(21) { col, row -> 100f - 5f * sqrt(((col - 10f) * (col - 10f) + (row - 10f) * (row - 10f))) }

        val ring = Isolines.of(top, 75).getValue(75).single()

        assertEquals(ring[0], ring[ring.size - 2], 0f)
        assertEquals(ring[1], ring[ring.size - 1], 0f)
        // Every point stands 5 cells from the top: (100 - 75) / 5.
        assertTrue(
            (0 until ring.size step 2).all {
                abs(
                    sqrt((ring[it] - 10) * (ring[it] - 10) + (ring[it + 1] - 10) * (ring[it + 1] - 10)) - 5,
                ) <
                    0.2f
            },
        )

        val unknown = grid(9) { col, _ -> if (col < 4) Float.NaN else col * 10f }
        assertEquals(setOf(50, 75), Isolines.of(unknown, 25).keys)
    }

    @Test
    fun `writes the web's layer and fields`() {
        val bytes =
            ContourTile.encode(
                mapOf(100 to listOf(floatArrayOf(0f, 0f, 8f, 8f)), 150 to listOf(floatArrayOf(1f, 0f, 1f, 8f))),
                8,
                100,
            )

        val layer = Vector.layer(bytes)

        assertEquals("contours", layer.name)
        assertEquals(4096, layer.extent)
        assertEquals(listOf(mapOf("ele" to 100, "level" to 1), mapOf("ele" to 150, "level" to 0)), layer.features.map { it.tags })
        assertEquals(listOf(0 to 0, 4096 to 4096), layer.features[0].points)
        assertEquals(listOf(512 to 0, 512 to 4096), layer.features[1].points)
        assertEquals(0, ContourTile.encode(emptyMap(), 8, 100).size)
    }

    @Test
    fun `tiles beside one another read the same height along their edge`() =
        runBlocking {
            // Ground that rises to the south, the same in every terrain tile of the world's pixels: a line of one height runs east.
            val contours =
                DemContours(
                    {
                        Archive(
                            (0..63)
                                .flatMap { x ->
                                    (0..63).map { y -> (6 to (x to y)) to byteArrayOf(x.toByte(), y.toByte()) }
                                }.toMap(),
                        )
                    },
                    heightsOf = { tile -> FloatArray(DemContours.TILE * DemContours.TILE) { tile[1] * 512f + it / DemContours.TILE } },
                    work = Dispatchers.Unconfined,
                )

            // Zoom 7 reads zoom 6; 64/64 and 65/64 are the two halves of one terrain tile, 65/64 and 66/64 of two.
            val tiles = listOf(32, 33, 34).map { Vector.layer(contours.tile(7, it, 40)) }

            val edges =
                tiles.map { tile ->
                    tile.features.associate { feature -> feature.tags.getValue("ele") to feature.points.map { it.second }.distinct() }
                }
            assertEquals(edges[0], edges[1])
            assertEquals(edges[1], edges[2])
            assertTrue(edges[0].isNotEmpty())
            assertTrue(
                "a line reaches both sides",
                tiles[1]
                    .features
                    .first()
                    .points
                    .map { it.first }
                    .let { 0 in it && 4096 in it },
            )
        }

    @Test
    fun `asks for ground it has read no second time, and drops the oldest when full`() =
        runBlocking {
            var asked = 0
            val folder = files.newFolder("terrain")
            val source = RangeReader { offset, length -> ByteArray(length) { offset.toByte() }.also { asked++ } }
            val kept = CachedRanges(folder, limit = 100, from = source)

            assertArrayEquals(ByteArray(40) { 1 }, kept.read(1, 40))
            assertArrayEquals(ByteArray(40) { 1 }, CachedRanges(folder, 100, source).read(1, 40))
            assertEquals("from the disk, also after the app has been gone", 1, asked)

            File(folder, "1-40").setLastModified(1_000)
            kept.read(2, 40)
            kept.read(3, 40)

            assertEquals(listOf("2-40", "3-40").filter { File(folder, it).exists() }, folder.list()!!.sorted())
            assertTrue(!File(folder, "1-40").exists())
        }

    private fun grid(
        side: Int,
        height: (Int, Int) -> Float,
    ) = HeightGrid(side, FloatArray(side * side) { height(it % side, it / side) })

    /** A small PMTiles 3 archive: a root that points to one leaf with all the [tiles], by zoom and place. */
    private class Archive(
        tiles: Map<Pair<Int, Pair<Int, Int>>, ByteArray>,
    ) : RangeReader {
        private val bytes: ByteArray

        init {
            val ordered =
                tiles.entries
                    .map { PmtilesArchive.tileId(it.key.first, it.key.second.first, it.key.second.second) to it.value }
                    .sortedBy { it.first }
            var at = 0L
            val leaf =
                directory(
                    ordered.map { (id, tile) -> Entry(id, at, tile.size, 1).also { at += tile.size } },
                )
            val root = directory(listOf(Entry(ordered.first().first, 0, leaf.size, 0)))
            val header = ByteBuffer.allocate(127).order(ByteOrder.LITTLE_ENDIAN)
            header.put("PMTiles".toByteArray()).put(3)
            val leavesAt = 127L + root.size
            header
                .putLong(8, 127)
                .putLong(16, root.size.toLong())
                .putLong(40, leavesAt)
                .putLong(56, leavesAt + leaf.size)
            header.put(97, 2).put(101, 12)
            bytes = header.array() + root + leaf + ordered.fold(ByteArray(0)) { all, it -> all + it.second }
        }

        override suspend fun read(
            offset: Long,
            length: Int,
        ): ByteArray = bytes.copyOfRange(offset.toInt(), offset.toInt() + length)

        private class Entry(
            val id: Long,
            val offset: Long,
            val length: Int,
            val run: Int,
        )

        private fun directory(entries: List<Entry>): ByteArray {
            val plain = ByteArrayOutputStream()

            fun varint(value: Long) {
                var rest = value
                while (rest >= 0x80) {
                    plain.write((rest.toInt() and 0x7f) or 0x80)
                    rest = rest ushr 7
                }
                plain.write(rest.toInt())
            }
            varint(entries.size.toLong())
            entries.forEachIndexed { i, entry -> varint(entry.id - if (i == 0) 0 else entries[i - 1].id) }
            entries.forEach { varint(it.run.toLong()) }
            entries.forEach { varint(it.length.toLong()) }
            entries.forEachIndexed { i, entry ->
                val follows = i > 0 && entry.offset == entries[i - 1].offset + entries[i - 1].length
                varint(if (follows) 0 else entry.offset + 1)
            }
            return ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(plain.toByteArray()) } }.toByteArray()
        }
    }

    /** Just enough of a Mapbox Vector Tile reader to check what was written. */
    private object Vector {
        class Feature(
            val tags: Map<String, Int>,
            val points: List<Pair<Int, Int>>,
        )

        class Layer(
            val name: String,
            val extent: Int,
            val features: List<Feature>,
        )

        private class Fields(
            val bytes: ByteArray,
        ) {
            var at = 0

            fun varint(): Int {
                var value = 0
                var shift = 0
                while (true) {
                    val byte = bytes[at++].toInt()
                    value = value or ((byte and 0x7f) shl shift)
                    if (byte and 0x80 == 0) return value
                    shift += 7
                }
            }

            /** Every field as its number and either a number or its bytes. */
            fun all(): List<Pair<Int, Any>> {
                val out = ArrayList<Pair<Int, Any>>()
                while (at < bytes.size) {
                    val key = varint()
                    if (key and 7 == 0) {
                        out.add((key shr 3) to varint())
                    } else {
                        val length = varint()
                        out.add((key shr 3) to bytes.copyOfRange(at, at + length))
                        at += length
                    }
                }
                return out
            }

            fun packed(): List<Int> = buildList { while (at < bytes.size) add(varint()) }
        }

        private fun unzig(value: Int) = (value ushr 1) xor -(value and 1)

        fun layer(tile: ByteArray): Layer {
            val fields = Fields(Fields(tile).all().single { it.first == 3 }.second as ByteArray).all()
            val keys = fields.filter { it.first == 3 }.map { String(it.second as ByteArray) }
            val values = fields.filter { it.first == 4 }.map { unzig(Fields(it.second as ByteArray).all().single().second as Int) }
            val features =
                fields.filter { it.first == 2 }.map { field ->
                    val parts = Fields(field.second as ByteArray).all().toMap()
                    val tags = Fields(parts.getValue(2) as ByteArray).packed().chunked(2).associate { keys[it[0]] to values[it[1]] }
                    val commands = Fields(parts.getValue(4) as ByteArray).packed()
                    val points = ArrayList<Pair<Int, Int>>()
                    var at = 0
                    var x = 0
                    var y = 0
                    while (at < commands.size) {
                        val count = commands[at++] shr 3
                        repeat(count) {
                            x += unzig(commands[at++])
                            y += unzig(commands[at++])
                            points.add(x to y)
                        }
                    }
                    Feature(tags, points)
                }
            return Layer(
                String(fields.single { it.first == 1 }.second as ByteArray),
                fields.single { it.first == 5 }.second as Int,
                features,
            )
        }
    }
}
