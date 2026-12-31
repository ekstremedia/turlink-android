package no.turlink.app.contributions.editor

import kotlinx.coroutines.runBlocking
import no.turlink.app.contributions.ContributionApi
import no.turlink.app.contributions.ContributionFailure
import no.turlink.app.contributions.SavedWalk
import no.turlink.app.contributions.WalkPlace
import no.turlink.app.contributions.WalkPoint
import no.turlink.app.recording.Geodesy
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.Zone
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class WalkPicturesTest {
    private val start = LatLon(0.0, 0.0)
    private val end = LatLon(0.0, 0.01)
    private val place = WalkPlace("marker", "hut", LatLon(0.02, 0.04), "  Hut ", " Note ", true, true, 0.0)
    private val points = listOf(WalkPoint(start, 1000, null, true), WalkPoint(end, 61_000, null, false))
    private val walk = SavedWalk("trip", "version", "", "", points, listOf(place), emptyList())
    private val zone = Zone(1, start.lat, start.lon, 100.0, null, 0.0, 0.4)
    private val pin = PhotoPin(end, "manual")
    private val photo = NewPicture(byteArrayOf(1, 2), start, 1000L, start)

    @Test
    fun cameraTimeUsesOriginalOffsetOrLocalDateAndRejectsBadTags() {
        val text = "2020:07:01 15:45:00"
        val expected = Instant.parse("2020-07-01T13:45:00Z").toEpochMilli()
        assertEquals(expected, capturedAt(text, "+02:00", ZoneId.of("UTC")))
        assertEquals(expected, capturedAt(text, null, ZoneId.of("Europe/Oslo")))
        assertNull(capturedAt("2020:02:31 15:45:00", "+02:00"))
        assertNull(capturedAt(text, "broken"))
        assertNull(capturedAt(null, null))
    }

    @Test
    fun timeFallbackNeedsARealFixInAnUnbrokenMinute() {
        assertEquals(start, recordedAt(points, 31_000))
        assertEquals(end, recordedAt(points, 31_001))
        assertNull(recordedAt(points, 61_001))
        assertNull(recordedAt(points, 0))
        assertNull(recordedAt(points, null))
        val paused = listOf(points.first(), points.last().copy(start = true))
        assertNull(recordedAt(paused, 31_001))
        assertEquals(end, recordedAt(paused, 61_000))
        assertNull(recordedAt(listOf(points.first(), points.last().copy(time = 61_001)), 31_001))
    }

    @Test
    fun snapToLineWithinOneHundredMetresAndNeverAcrossAGap() {
        val line = requireNotNull(photoLine(points))
        val gps = LatLon(0.0001, 0.005)
        val spot = requireNotNull(guessPin(line, gps, true))
        assertEquals("gps", spot.method)
        assertTrue(Geodesy.between(spot.at, LatLon(0.0, 0.005)) < 0.01)
        assertEquals("time", guessPin(line, end, false)?.method)
        assertNull(guessPin(line, place.at, true))
        val next = WalkPoint(LatLon(0.0, 0.11), 65_000, null, true)
        val split = photoLine(points + next + next.copy(at = LatLon(0.0, 0.12), start = false))
        assertNull(guessPin(split, LatLon(0.0, 0.05), true))
        assertEquals(next.at, guessPin(split, next.at, true)?.at)
    }

    @Test
    fun markerUploadNeedsAnExactPinAndOwnsNeitherPublicFlagsNorCameraCoordinates() {
        val body = photo.body(walk.revision, pin, place)
        assertEquals("version", body.getString("revision"))
        assertEquals("marker", body.getString("place_id"))
        assertEquals("manual", body.getString("method"))
        assertEquals(place.at.lon, body.getDouble("lon"), 0.0)
        assertEquals(place.at.lat, body.getDouble("lat"), 0.0)
        assertEquals(start.lon, body.getJSONObject("gps").getDouble("lon"), 0.0)
        assertEquals(1000L, body.getLong("taken_at_ms"))
        assertFalse(body.has("public"))
        assertFalse(body.has("place_kind"))
        assertFalse(place.body().getBoolean("show_near_ends"))
        assertEquals("Hut", place.body().getString("name"))
        assertEquals("Note", place.body().getString("note"))
    }

    @Test
    fun ordinaryPrivatePhotosCanBeUnplaced() {
        val body = NewPicture(byteArrayOf(3), null, null, null).body("r", null, null)
        assertFalse(body.has("gps"))
        assertFalse(body.has("taken_at_ms"))
        assertFalse(body.has("place_id"))
        val clear = pinBody(null)
        assertEquals(3, clear.length())
        for (field in listOf("lon", "lat", "method")) {
            assertTrue(clear.isNull(field))
            assertTrue(body.isNull(field))
        }
    }

    @Test
    fun hiddenSourceOrPinOrUnreadableZoneBlocksEvenAMarkerUpload() {
        val api = Fake()
        api.zones = listOf(zone)
        assertThrows(HiddenPicture::class.java) { runBlocking { uploadPicture(api, walk, photo, pin, place) } }
        assertThrows(HiddenPicture::class.java) { runBlocking { uploadPicture(api, walk, photo, null, null) } }
        assertThrows(HiddenPicture::class.java) { checkPositions(api.zones, end, start) }
        assertThrows(HiddenPicture::class.java) { checkPositions(listOf(zone.copy(radius = Double.NaN)), null) }
        checkPositions(api.zones, end, place.at)
        assertEquals(0, api.calls)
    }

    @Test
    fun olderServerRefusalNeverRetriesAsAnOrdinaryPhoto() {
        val api = Fake()
        api.status = 422
        val failure = assertThrows(ContributionFailure::class.java) { runBlocking { uploadPicture(api, walk, photo, pin, place) } }
        assertEquals(422, failure.status)
        assertEquals(1, api.calls)
        api.status = 201
        val uncertain = assertThrows(ContributionFailure::class.java) { runBlocking { uploadPicture(api, walk, photo, pin, place) } }
        assertEquals(0, uncertain.status)
        assertEquals(2, api.calls)
        api.answer.put("place_id", place.id)
        runBlocking { uploadPicture(api, walk, photo, pin, place) }
        assertEquals(3, api.calls)
    }

    private class Fake : ContributionApi {
        var calls = 0
        var zones = emptyList<Zone>()
        var status = 201
        val answer = JSONObject().put("id", "test")

        override suspend fun zones() = zones

        override suspend fun image(
            id: String,
            thumbnail: Boolean,
        ): ByteArray = error("No gallery read")

        override suspend fun request(
            method: String,
            path: String,
            body: JSONObject?,
        ): JSONObject {
            ++calls
            assertEquals("POST", method)
            assertEquals("route-photos/for/trip/trip", path)
            assertEquals("marker", body?.getString("place_id"))
            if (status != 201) throw ContributionFailure(status)
            return answer
        }
    }
}
