package no.turlink.app.map.contours

import android.graphics.BitmapFactory
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import no.turlink.app.map.MapRetry
import org.maplibre.android.style.sources.CustomVectorTileProvider
import org.maplibre.android.style.sources.TileData
import java.io.IOException

/**
 * Contour tiles made on the phone from our own terrain archive (R35), for MapLibre's custom vector source: MapLibre Native has no
 * contour source of its own, and the web's (`maplibre-contour`) is JavaScript. A tile at zoom z is read from the terrain at z-1, as
 * the web's `overzoom: 1` does, and past the archive's deepest zoom from an ever smaller square of it. The few terrain tiles read
 * last are kept decoded, since neighbouring contour tiles share them.
 *
 * [terrain] opens the archive when the first tile is wanted, and once more when the one that was open is gone.
 */
class DemContours(
    private val terrain: suspend () -> RangeReader,
    private val heightsOf: (ByteArray) -> FloatArray = ::terrariumHeights,
    private val work: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(THREADS),
    private val retry: MapRetry = MapRetry.shared,
) : CustomVectorTileProvider {
    private val opening = Mutex()
    private var opened: PmtilesArchive? = null
    private val scope = CoroutineScope(SupervisorJob() + work)
    private val kept = LinkedHashMap<Long, Deferred<FloatArray?>>(KEPT * 2, 0.75f, true)

    /**
     * The tile, however long it takes: MapLibre asks once for as long as the tile stays in view, and cancels this when it leaves. One
     * whose terrain could not be read is tried again when [retry] says. An archive that is gone is opened anew once, by the address the
     * map's style has then, and is not asked for again if that is no better.
     */
    override suspend fun fetchTile(
        z: Int,
        x: Int,
        y: Int,
    ): TileData {
        var tries = 0
        var reopened = false
        while (true) {
            val since = retry.mark()
            try {
                return TileData.Mvt(tile(z, x, y))
            } catch (error: ArchiveGone) {
                if (reopened) throw error
                reopened = true
            } catch (_: IOException) {
                retry.pause(tries++, since)
            }
        }
    }

    private suspend fun archive(): PmtilesArchive = opening.withLock { opened ?: PmtilesArchive(terrain()).also { opened = it } }

    /** What [read] has of the open archive. One that is gone is closed. */
    private suspend fun <T> reading(read: suspend (PmtilesArchive) -> T): T {
        val from = archive()
        return try {
            read(from)
        } catch (error: ArchiveGone) {
            opening.withLock { if (opened === from) opened = null }
            throw error
        }
    }

    /** The vector tile at [z]/[x]/[y]: empty where no line crosses it or the terrain has nothing. */
    suspend fun tile(
        z: Int,
        x: Int,
        y: Int,
    ): ByteArray =
        withContext(work) {
            val demZoom = minOf(z - 1, reading { it.maxZoom() })
            val cells = TILE shr (z - demZoom)
            val (minor, major) = INTERVALS.getValue(z.coerceIn(FIRST_ZOOM, LAST_ZOOM))
            val grid = grid(demZoom, x.toLong() * cells, y.toLong() * cells, cells)
            val tolerance = TOLERANCE * cells / ContourTile.EXTENT
            val lines = Isolines.of(grid, minor).mapValues { (_, parts) -> parts.map { Isolines.simplified(it, tolerance) } }
            ContourTile.encode(lines, cells, major)
        }

    /**
     * The heights at the pixel corners of the [cells] wide square whose north-west corner is the pixel [left], [top] of the whole
     * world at [zoom]. A corner is the mean of the four pixels around it, so that neighbouring tiles read the same along their edge.
     */
    private suspend fun grid(
        zoom: Int,
        left: Long,
        top: Long,
        cells: Int,
    ): HeightGrid {
        val world = 1L shl zoom
        // The terrain tiles the corners touch, row by row; east of the last one the world begins again, north and south it ends.
        val west = Math.floorDiv(left - 1, TILE.toLong())
        val north = Math.floorDiv(top - 1, TILE.toLong())
        val across = (Math.floorDiv(left + cells, TILE.toLong()) - west + 1).toInt()
        val down = (Math.floorDiv(top + cells, TILE.toLong()) - north + 1).toInt()
        val needed = arrayOfNulls<FloatArray>(across * down)
        for (i in needed.indices) {
            val ty = north + i / across
            if (ty in 0 until world) needed[i] = heights(zoom, Math.floorMod(west + i % across, world).toInt(), ty.toInt()).await()
        }

        fun pixel(
            px: Long,
            py: Long,
        ): Float {
            val at = (Math.floorDiv(py, TILE.toLong()) - north) * across + (Math.floorDiv(px, TILE.toLong()) - west)
            val tile = needed[at.toInt()] ?: return Float.NaN
            return tile[(Math.floorMod(py, TILE.toLong()) * TILE + Math.floorMod(px, TILE.toLong())).toInt()]
        }
        val side = cells + 1
        val metres = FloatArray(side * side)
        for (row in 0 until side) {
            val py = top + row
            for (col in 0 until side) {
                val px = left + col
                metres[row * side + col] = (pixel(px - 1, py - 1) + pixel(px, py - 1) + pixel(px - 1, py) + pixel(px, py)) / 4f
            }
        }
        return HeightGrid(side, metres)
    }

    /** Share each decoded terrain tile and its in-flight request with public route elevation profiles. */
    internal suspend fun terrainTile(
        z: Int,
        x: Int,
        y: Int,
    ): FloatArray? = heights(z, x, y).await()

    private fun heights(
        z: Int,
        x: Int,
        y: Int,
    ): Deferred<FloatArray?> =
        synchronized(kept) {
            val key = (z.toLong() shl 58) or (x.toLong() shl 29) or y.toLong()
            // One that failed (no network) counts as cancelled and is asked for again.
            kept[key]?.takeUnless { it.isCancelled } ?: scope.async { read(z, x, y) }.also {
                kept[key] = it
                if (kept.size > KEPT) kept.remove(kept.keys.first())
            }
        }

    private suspend fun read(
        z: Int,
        x: Int,
        y: Int,
    ): FloatArray? {
        val bytes = reading { it.tile(z, x, y) } ?: return null
        val metres = heightsOf(bytes)
        if (metres.size != TILE * TILE) throw IOException("a terrain tile of ${metres.size} heights")
        return metres
    }

    companion object {
        /** The side of a terrain tile in pixels. */
        const val TILE = 512

        /** The zooms that have their own line intervals and widths, as the web's source; deeper tiles keep those of the last. */
        const val FIRST_ZOOM = 10
        const val LAST_ZOOM = 14

        /** The threads that make tiles: few, so that the map keeps the others. */
        const val THREADS = 2

        /** The web's `CONTOUR_THRESHOLDS`: the metres between minor and between major lines at each zoom. */
        private val INTERVALS =
            mapOf(10 to (200 to 1000), 11 to (100 to 500), 12 to (50 to 250), 13 to (20 to 100), 14 to (10 to 50))

        /** How far a line may move to lose a point, in the tile's 4096 units. */
        private const val TOLERANCE = 4f
        private const val KEPT = 16
    }
}

/** The heights of a terrain picture (terrarium: red times 256, plus green, plus blue over 256, less 32768). */
private fun terrariumHeights(picture: ByteArray): FloatArray {
    val bitmap = BitmapFactory.decodeByteArray(picture, 0, picture.size) ?: throw IOException("not a picture")
    val pixels = IntArray(bitmap.width * bitmap.height)
    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    bitmap.recycle()
    return FloatArray(pixels.size) { (pixels[it] and 0xffffff) / 256f - 32768f }
}
