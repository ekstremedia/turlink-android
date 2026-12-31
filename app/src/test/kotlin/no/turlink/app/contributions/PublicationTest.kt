package no.turlink.app.contributions

import no.turlink.app.recording.LatLon
import no.turlink.app.recording.UploadFailure
import no.turlink.app.recording.Walk
import no.turlink.app.recording.Zones
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PublicationTest {
    private val line = List(11) { WalkPoint(LatLon(0.0, it / 1000.0), 1000L * it, null, it == 0 || it == 6) }
    private val hut = WalkPlace("place", "hut", LatLon(0.01, 0.003), "Hut", "", false, false, 330.0, 333.0)
    private val photo = WalkPhoto("picture", hut.at, "manual", null, hut.id, 789)
    private val walk = SavedWalk("walk", "version", "Walk", "", line, listOf(hut), listOf(photo))

    @Test
    fun anUploadCannotBeRetriedForARejectedOrMissingWalk() {
        val local = Walk("walk", "a1", 0L, running = false)
        assertTrue(local.needsContributionUpload())
        assertFalse(local.copy(endSent = true, created = true).needsContributionUpload())
        UploadFailure.entries.forEach { failure ->
            assertThrows(UnavailableWalk::class.java) { local.copy(failed = failure).needsContributionUpload() }
        }
        assertThrows(UnavailableWalk::class.java) { local.copy(endSent = true).needsContributionUpload() }
    }

    @Test fun hidesEndsAndRequiresAnExplicitChoiceForEachGapPlaceAndPhoto() {
        val source = Publication(walk, 200)
        val start = source.initial()
        assertEquals(2..8, start.cut)
        assertEquals(1, source.gaps(start.cut))
        assertTrue(start.places.isEmpty() && start.photos.isEmpty() && !start.join)
        val picked = start.copy(places = setOf(hut.id), photos = setOf(photo.id), accepted = true, walked = true)
        assertThrows(IllegalArgumentException::class.java) { source.body(picked, "terms", "en", emptyList()) }
        val json = source.body(picked.copy(join = true), "terms", "en", emptyList())
        assertEquals("version", json.getString("trip_revision"))
        assertTrue(json.getBoolean("join_gaps"))
        assertEquals("picture", json.getJSONArray("photo_ids").getString(0))
        val route = json.getJSONObject("route")
        assertEquals(7, route.getJSONArray("segments").getJSONArray(0).length())
        assertFalse(route.toString().contains("uuid"))
        assertFalse(route.toString().contains("taken_at"))
        assertEquals("Hut", route.getJSONArray("places").getJSONObject(0).getString("name"))
        assertTrue(picked.resized(4..8).places.isEmpty())
        assertTrue(picked.resized(4..8).photos.isEmpty())
        assertFalse(picked.resized(4..8).accepted)
    }

    @Test fun hidesPrivateExcludedAndAmbiguousPlaces() {
        val source = Publication(walk, 200)
        assertFalse(source.includes(hut.copy(onlyForMe = true), 0..10))
        assertFalse(source.includes(hut.copy(edge = 1.0), 0..10))
        assertTrue(source.includes(hut.copy(edge = 1.0, showNearEnds = true), 0..10))
        assertFalse(source.includes(hut.copy(along = source.metres[6]), 6..10))
        assertFalse(source.includes(hut, 4..10))
    }

    @Test fun rejectsHiddenCameraEvenWhenItsPinMovedAndRequiresMatchingPlace() {
        val camera = LatLon(0.1, 0.1)
        val zone = Zones.create(1, camera, 100.0) { 0.0 }
        val source = Publication(walk.copy(photos = listOf(photo.copy(gps = camera))), 200)
        val draft = source.initial().copy(join = true, accepted = true, walked = true, photos = setOf(photo.id))
        assertThrows(IllegalArgumentException::class.java) { source.body(draft, "v", "en", emptyList()) }
        assertThrows(HiddenLocation::class.java) { source.body(draft.copy(places = setOf(hut.id)), "v", "en", listOf(zone)) }
    }

    @Test fun onlyPlacedPhotosOnTheChosenSectionCanGo() {
        val ordinary = photo.copy(placeId = null, at = line[3].at)
        val source =
            Publication(
                walk.copy(
                    photos =
                        listOf(
                            ordinary,
                            ordinary.copy(id = "outside", at = line.first().at),
                            ordinary.copy(id = "unplaced", at = null),
                        ),
                ),
                200,
            )
        assertEquals(listOf(ordinary), source.eligible(source.initial()))
    }

    @Test fun editorReadsOnlyTheCompleteFinishedVersion() {
        val body =
            JSONObject(
                """{"trip":{"uuid":"w","ended_at_ms":200,"totals":{"point_count":2}},"revision":"v",
           "track":{"count":2,"lat":[0,1],"lon":[0,1],"t":[100,200],"ele":[null,3],"starts":[1]}}""",
            )
        val album = JSONObject("""{"photos":[]}""")
        assertTrue(savedWalk("w", body, album).points.last().start)
        body.getJSONObject("trip").getJSONObject("totals").put("point_count", 3)
        assertThrows(IllegalArgumentException::class.java) { savedWalk("w", body, album) }
    }

    @Test
    fun movingOrRemovingAnIncludedPhotoRequiresAFreshPreview() {
        val source = Publication(walk, 200)
        source.checkAlbum(emptySet(), emptyList())
        source.checkAlbum(setOf(photo.id), listOf(photo))
        assertThrows(ContributionFailure::class.java) { source.checkAlbum(setOf(photo.id), emptyList()) }
        assertThrows(ContributionFailure::class.java) {
            source.checkAlbum(setOf(photo.id), listOf(photo.copy(at = line[4].at)))
        }
    }

    @Test
    fun aStraightJoinAcrossAZoneRequiresConfirmationAndUsesTheAccountMargin() {
        val split = line.mapIndexed { i, p -> if (i < 6) p else p.copy(at = LatLon(0.0, p.at.lon + 0.02)) }
        val source = Publication(walk.copy(points = split), 0)
        assertEquals(split.indices, source.initial().cut)
        val zones = listOf(Zones.create(1, LatLon(0.0, 0.015), 100.0) { 0.0 })
        assertTrue(source.hasLongLeg(split.indices))
        assertFalse(source.hasLongLeg(0..5))
        assertTrue(source.crosses(split.indices, zones))
        assertFalse(source.crosses(0..5, zones))
    }
}
