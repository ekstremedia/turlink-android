package no.turlink.app.routes

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import no.turlink.app.map.contours.DemContours
import no.turlink.app.recording.HeightFix
import no.turlink.app.recording.Numbers
import no.turlink.app.trips.LonLatPoint
import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.tan

/** Public terrain only. Use the same sampling and request limits as the website's follow-profile.ts. */
internal data class RouteTerrain(
    val samples: List<HeightSample>,
    val ascentM: Double,
    val minutes: Int?,
)

/** R39. Round the complete estimate once. A journey shorter than the rounding interval never says zero minutes. */
internal fun walkingMinutes(
    metres: Double,
    climbM: Double,
): Int = ((metres / 4_000 * 60 + climbM / 100 * 10) / 10).roundToInt().coerceAtLeast(1) * 10

private const val ZOOM = 12
private const val SIDE = DemContours.TILE
private const val MAX_INTERVALS = 128
private const val MAX_TILES = 8
private const val BATCH = 2
private const val MAX_LATITUDE = 85.0511287798

private data class Pixel(
    val x: Int,
    val y: Int,
    val u: Double,
    val v: Double,
)

/** A fractional position in a 512-pixel Web Mercator tile. */
private fun LonLatPoint.pixel(): Pixel? {
    if (lat !in -MAX_LATITUDE..MAX_LATITUDE || lon !in -180.0..180.0) return null
    val size = 1 shl ZOOM
    val x = (lon + 180) / 360 * size
    val y = (1 - asinh(tan(Math.toRadians(lat))) / PI) / 2 * size
    val column = x.toInt().coerceIn(0, size - 1)
    val row = y.toInt().coerceIn(0, size - 1)
    return Pixel(column, row, (x - column) * SIDE, (y - row) * SIDE)
}

/** Bilinear mix at pixel centres. The nearest pixel is repeated at a tile's edge, as on the website. */
internal fun heightOnTile(
    heights: FloatArray,
    u: Double,
    v: Double,
): Double {
    val x = (u - 0.5).coerceIn(0.0, SIDE - 1.0)
    val y = (v - 0.5).coerceIn(0.0, SIDE - 1.0)
    val col = x.toInt()
    val row = y.toInt()

    fun along(r: Int): Double {
        val left = heights[r * SIDE + col]
        val right = heights[r * SIDE + minOf(col + 1, SIDE - 1)]
        return left + (right - left) * (x - col)
    }

    val top = along(row)
    return top + (along(minOf(row + 1, SIDE - 1)) - top) * (y - row)
}

/**
 * Sample equally spaced points on the selected catalogue line. Check the entire budget before the first terrain read.
 * Missing terrain, an unreadable tile or an interrupted connection leaves the rest of the preview usable.
 */
internal suspend fun terrainProfile(
    preview: RoutePreview,
    tile: suspend (Int, Int, Int) -> FloatArray?,
): RouteTerrain? {
    val facts = preview.summary
    if (facts.byWalker || preview.notice.byWalker || facts.shape.combined || facts.crossing != null) return null
    val total = (facts.totalM ?: facts.lengthM)?.takeIf { it > 0 } ?: return null
    val line = ProfileLine(preview.lines.singleOrNull() ?: return null)
    val returns = facts.finish == RouteFinish.RETURN_SAME_WAY
    val count = minOf(if (returns) MAX_INTERVALS / 2 else MAX_INTERVALS, ceil(line.length / 30).toInt())
    if (count < 1) return null
    val pixels =
        (0..count).map { index ->
            line.point(index.toDouble() / count, returns = false)?.pixel() ?: return null
        }
    val tiles = pixels.indices.groupBy { pixels[it].let { p -> p.x to p.y } }
    if (tiles.size > MAX_TILES) return null
    val levels = DoubleArray(pixels.size)
    try {
        for (batch in tiles.entries.chunked(BATCH)) {
            val decoded = coroutineScope { batch.map { (key, _) -> async { tile(ZOOM, key.first, key.second) } }.awaitAll() }
            for ((i, entry) in batch.withIndex()) {
                val data = decoded[i]?.takeIf { it.size == SIDE * SIDE } ?: return null
                for (index in entry.value) {
                    val p = pixels[index]
                    val height = heightOnTile(data, p.u, p.v).takeIf { it.isFinite() } ?: return null
                    levels[index] = (height * 10).roundToInt() / 10.0
                }
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        return null
    }
    val intervals = if (returns) 2 * count else count
    val samples =
        (0..intervals).map { index ->
            HeightSample(total * index / intervals, levels[if (index > count) intervals - index else index])
        }
    val ascent = Numbers.ascent(listOf(samples.map { HeightFix(it.height) })) ?: return null
    return RouteTerrain(samples, ascent, if (facts.activity == RouteActivity.WALKING) walkingMinutes(total, ascent) else null)
}
