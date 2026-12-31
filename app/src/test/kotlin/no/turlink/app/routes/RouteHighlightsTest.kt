package no.turlink.app.routes

import kotlinx.coroutines.runBlocking
import no.turlink.app.contributions.ContributionFailure
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.ui.map.RouteShowcase
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Public images, markers and profile use the same published revision and are independent of the owner's private album. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RouteHighlightsTest {
    private val first = "12000000-0000-4000-8000-000000000001"
    private val second = "12000000-0000-4000-8000-000000000002"
    private val body =
        walkerPreviewBody("w") {
            put("places", JSONArray("""[{"kind":"water","name":"Spring","note":"By the path","lat":60,"lon":10}]"""))
            put("months", JSONArray("[4,5,6]"))
            put("suitable", JSONArray("""["children","stroller"]"""))
            put("ascent_m", 348.5)
            put("duration_s", 3600)
            put("walked_on", "2026-04-10")
            put("profile", JSONArray("[[10,0],[20,100],[110,10]]"))
        }
    private val pictures =
        JSONObject(
            """{"photos":[{"id":"$first","lat":60,"lon":10,"place_kind":"water","photographer":"Example"},
            {"id":"$second","lat":60,"lon":10,"taken_at_ms":12}]}""",
        )

    @Test
    fun previewKeepsTheDetailsAndInterpolatesByDistance() {
        val notes = RoutesJson.preview(body)!!.notes!!
        assertEquals(listOf(4, 5, 6), notes.months)
        assertEquals(listOf("children", "stroller"), notes.suitable)
        assertEquals(348.5, notes.ascentM)
        assertEquals(3600.0, notes.durationS)
        assertEquals("2026-04-10", notes.walkedOn)
        assertEquals(HeightSample(15.0, 50.0), notes.profile.reading(0.05))
        assertEquals(HeightSample(60.0, 60.0), notes.profile.reading(0.5))
        assertEquals("By the path", notes.places.single().note)
        body.getJSONObject("community").put("profile", JSONArray("[[10,0],[10,100]]"))
        assertNull(RoutesJson.preview(body))
    }

    @Test
    fun offlineGuidanceRestoresThePreviewButNeverAStaleRoute() {
        val preview = RoutesJson.preview(body)!!
        val story = RouteStory(preview)
        val marked = MarkedRoute("w", story = story)
        assertEquals(story, MarkedRoute.ofJson(marked.toJson()).story)
        assertNull(MarkedRoute.ofJson(marked.copy(id = "another").toJson()).story)
        val broken = JSONObject(marked.toJson())
        broken.getJSONObject("story").put("revision", 9)
        assertNull(MarkedRoute.ofJson(broken.toString()).story)
    }

    @Test
    fun anOutAndBackRetracesTheLineEvenWithRepeatedVertices() {
        val start = LonLatPoint(1.0, 2.0)
        val end = LonLatPoint(2.0, 2.0)
        val line = ProfileLine(listOf(start, start, end))
        assertEquals(end, line.point(0.5, returns = true))
        assertEquals(start, line.point(1.0, returns = true))
        assertEquals(line.point(0.25, true), line.point(0.75, true))
        assertEquals(1.5, line.point(0.5, false)!!.lon, 1e-6)
        assertNull(ProfileLine(listOf(start, start)).point(0.5, false))
    }

    @Test
    fun onlyExplicitlyAttachedPicturesAppearOnAPlace() =
        runBlocking {
            val preview = RoutesJson.preview(body)!!
            val point = preview.notes!!.places.single()
            val photos = RoutesJson.photos(pictures)!!
            assertTrue(photos.first().belongsTo(point))
            assertFalse(photos.last().belongsTo(point))
            assertFalse(photos.first().belongsTo(point.copy(kind = "hut")))
            assertEquals("Example", photos.first().photographer)
            assertEquals(12L, photos.last().takenAtMs)
            var zoom: LonLatPoint? = null
            val details =
                RouteShowcase(RouteStory(preview), { zoom = it }, read = { id, revision ->
                    assertEquals("w", id)
                    assertEquals("41", revision)
                    photos
                })
            details.load()
            assertEquals(listOf(RoutePin.Kind.WATER), details.pins.map { it.kind })
            assertEquals(listOf(second), details.placedPhotos.map { it.id })
            details.collapsed = true
            assertTrue(details.pins.isEmpty())
            assertFalse(details.press("place-0"))
            assertTrue(details.press(second))
            assertEquals(1, details.album!!.first)
            details.show(point.at, photos.last())
            assertEquals(second, details.selectedPhoto)
            details.collapsed = false
            assertTrue(details.press("place-0"))
            assertEquals(point, details.place)
            details.show(point.at, photos.first())
            assertEquals(listOf(first, second), details.placedPhotos.map { it.id })
            details.show(point.at)
            assertEquals(listOf(second), details.placedPhotos.map { it.id })
            assertEquals(point.at, zoom)
            assertNull(details.place)
            assertTrue(details.press(second))
            assertEquals(1, details.album!!.first)
            assertFalse(details.press("place-99"))
            assertFalse(details.press("unknown"))
        }

    @Test
    fun aMissingAlbumOrChangedRouteIsNeverShownAsEmpty() =
        runBlocking {
            val preview = RoutesJson.preview(body)!!
            val details = RouteShowcase(RouteStory(preview), {}, read = { _, _ -> throw ContributionFailure(409) })
            details.load()
            assertTrue(details.failed)
            assertTrue(details.stale)
            assertNull(details.photos)
            assertTrue(details.press("place-0"))
        }

    @Test
    fun malformedPhotoIdentifiersAndInvalidCoordinatesAreRefused() {
        val image = pictures.getJSONArray("photos").getJSONObject(0)
        image.put("id", "../me")
        assertNull(RoutesJson.photos(pictures))
        image.put("id", first).put("lat", 200)
        assertNull(RoutesJson.photos(pictures))
        image.put("lat", 60).put("id", second)
        assertNull(RoutesJson.photos(pictures))
        assertEquals(emptyList<RoutePhoto>(), RoutesJson.photos(JSONObject("""{"photos":[]}""")))
    }
}
