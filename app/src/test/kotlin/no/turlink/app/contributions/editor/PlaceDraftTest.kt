package no.turlink.app.contributions.editor

import kotlinx.coroutines.test.runTest
import no.turlink.app.contributions.ContributionApi
import no.turlink.app.contributions.WalkPlace
import no.turlink.app.contributions.WalkPoint
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.Zone
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** An exception applies to one position and never overrides an on-device hidden zone. */
class PlaceDraftTest {
    private val start = LatLon(0.0, 0.0)
    private val end = LatLon(0.0, 0.01)
    private val points = listOf(WalkPoint(start, 0, null, true), WalkPoint(end, 1, null, false))
    private val place = WalkPlace("p", "hut", start, "Hut", "", false, true, 0.0)

    @Test
    fun onlyASharedMarkerInsideTheConfiguredMarginCanOfferAnException() {
        val page = Page.Place(null, start)
        assertFalse(page.canShowNearEnds(200))
        page.move(start, points)
        assertFalse(page.canShowNearEnds(0))
        assertTrue(page.canShowNearEnds(200))
        page.draft.value = place.copy(edge = 200.0)
        assertFalse(page.canShowNearEnds(200))
        assertTrue(page.canShowNearEnds(201))
        page.setPrivate(true)
        assertFalse(page.canShowNearEnds(201))
        page.setPrivate(false)
        assertFalse(page.draft.value.showNearEnds)
    }

    @Test
    fun movesMeasureBothEndsInAStraightLineAndForgetAnyPriorConsent() {
        val page = Page.Place(place, start)
        page.move(end, points)
        assertTrue(page.canShowNearEnds(100))
        assertFalse(
            page.draft.value
                .body()
                .getBoolean("show_near_ends"),
        )
        assertEquals("Hut", page.draft.value.name)
        page.move(LatLon(0.002, end.lon), points)
        assertFalse(page.canShowNearEnds(200))
        page.move(LatLon(0.0, 0.005), points)
        assertFalse(page.canShowNearEnds(200))
        page.move(start, points)
        assertTrue(page.canShowNearEnds(200))
        assertFalse(page.draft.value.showNearEnds)
    }

    @Test
    fun theLatestZonesAreCheckedBeforeEverySaveEvenWithAnException() =
        runTest {
            var hidden = false
            var writes = 0
            val api =
                object : ContributionApi {
                    override suspend fun zones() = if (hidden) listOf(Zone(1, start.lat, start.lon, 100.0, null, 0.0, 0.4)) else emptyList()

                    override suspend fun image(
                        id: String,
                        thumbnail: Boolean,
                    ): ByteArray = error("Unexpected image read")

                    override suspend fun request(
                        method: String,
                        path: String,
                        body: JSONObject?,
                    ): JSONObject {
                        assertEquals("PUT", method)
                        assertEquals("trips/walk/places/p", path)
                        writes++
                        return JSONObject()
                    }
                }
            api.savePlace("walk", place)
            hidden = true
            val failure = runCatching { api.savePlace("walk", place) }.exceptionOrNull()
            assertTrue(failure is HiddenPicture)
            assertEquals(1, writes)
        }
}
