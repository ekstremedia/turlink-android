package no.turlink.app.routes

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import no.turlink.app.trips.LonLatPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** Synthetic catalogue lines and 512-pixel tiles. No device location or network is involved. */
class RouteTerrainTest {
    private val point = LonLatPoint(10.1, 60.1)
    private val line = listOf(point, point, LonLatPoint(10.11, 60.1))
    private val preview = RoutesJson.preview(previewBody(routeBody("a")))!!.copy(lines = listOf(line))
    private val flat = FloatArray(512 * 512) { 83.75f }

    @Test
    fun theWalkingEstimateRoundsTheCombinedMinutes() {
        assertEquals(140, walkingMinutes(7600.0, 263.0))
        assertEquals(60, walkingMinutes(4000.0, 0.0))
        assertEquals(70, walkingMinutes(4000.0, 50.0))
    }

    @Test
    fun bilinearMixUsesPixelCentresAndClampsTheEdge() {
        val tile =
            FloatArray(512 * 512).also {
                it[1] = 100f
                it[512] = 200f
                it[513] = 300f
            }
        assertEquals(150.0, heightOnTile(tile, 1.0, 1.0), 0.001)
        assertEquals(100.0, heightOnTile(tile, 0.0, 1.0), 0.001)
        assertEquals(0.0, heightOnTile(tile, 0.0, 0.0), 0.001)
    }

    @Test
    fun deduplicatedTilesAtZoomTwelveGiveACompleteProfile() =
        runBlocking {
            val seen = mutableSetOf<Pair<Int, Int>>()
            val result =
                terrainProfile(preview) { z, x, y ->
                    assertEquals(12, z)
                    assertTrue(seen.add(x to y))
                    flat
                }!!
            assertEquals(2, seen.size)
            assertEquals(HeightSample(0.0, 83.8), result.samples.first())
            assertEquals(HeightSample(4210.0, 83.8), result.samples.last())
            assertEquals(0.0, result.ascentM, 0.001)
            assertEquals(60, result.minutes)
            assertTrue(result.samples.size in 2..129)
        }

    @Test
    fun noReadsForBranchesWalkerProfilesOrMoreThanEightTiles() =
        runBlocking {
            val world = listOf(point, LonLatPoint(15.0, 60.1))
            val skipped =
                listOf(
                    preview.copy(lines = listOf(line, line)),
                    preview.copy(lines = listOf(world)),
                    preview.copy(lines = listOf(listOf(point, point))),
                    preview.copy(summary = preview.summary.copy(shape = RouteShape.NETWORK)),
                    RoutesJson.preview(walkerPreviewBody("w"))!!,
                )
            var reads = 0
            for (route in skipped) {
                assertNull(
                    terrainProfile(route) { _, _, _ ->
                        reads++
                        flat
                    },
                )
            }
            assertEquals(0, reads)
        }

    @Test
    fun twoReadsAtATimeAndTheWayBackDoesNotReadAgain() =
        runBlocking {
            val there = listOf(point, LonLatPoint(10.5, 60.1))
            val trip =
                preview.copy(
                    lines = listOf(there),
                    summary = preview.summary.copy(outing = true, finish = RouteFinish.RETURN_SAME_WAY, totalM = 44_000.0),
                )
            val seen = mutableSetOf<Pair<Int, Int>>()
            var active = 0
            var peak = 0
            val result =
                terrainProfile(trip) { _, x, y ->
                    assertTrue(seen.add(x to y))
                    peak = maxOf(++active, peak)
                    delay(1)
                    active--
                    FloatArray(flat.size) { x.toFloat() }
                }!!
            assertEquals(2, peak)
            assertEquals(129, result.samples.size)
            assertEquals(result.samples.map { it.height }, result.samples.map { it.height }.reversed())
            assertEquals(44_000.0, result.samples.last().distance, 0.001)
        }

    @Test
    fun missingHeightsAndNetworkFailureLeaveNoPartialGraph() =
        runBlocking {
            assertNull(terrainProfile(preview) { _, _, _ -> null })
            assertNull(terrainProfile(preview) { _, _, _ -> throw IOException() })
            assertNull(terrainProfile(preview) { _, _, _ -> FloatArray(512 * 512) { Float.NaN } })
            assertNull(terrainProfile(preview) { _, _, _ -> FloatArray(3) })
        }

    @Test
    fun closingTheSheetCancelsTheRead() {
        assertThrows(CancellationException::class.java) {
            runBlocking { terrainProfile(preview) { _, _, _ -> throw CancellationException() } }
        }
    }
}
