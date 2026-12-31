package no.turlink.app.trips

import no.turlink.app.serverAnswer
import no.turlink.app.sync.Reply
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** How the app reads what `docs/app-api.md` ("Old trips on the map", "One trip and its track", "My trips") answers: only what is sure. */
class TripsJsonTest {
    private fun json(text: String) = JSONObject(text)

    @Test
    fun `ghosts are the multi line strings of a feature collection, short runs and strangers left out`() {
        val body =
            json(
                """{"type":"FeatureCollection","features":[
                {"type":"Feature","properties":{"uuid":"a","name":"Askjem","started_at_ms":5,"distance_m":1200.5},
                 "geometry":{"type":"MultiLineString","coordinates":[[[10.0,60.0],[10.1,60.1]],[[10.2,60.2]]]}},
                {"type":"Feature","properties":{"started_at_ms":5},"geometry":{"type":"MultiLineString","coordinates":[[[1,2],[3,4]]]}},
                {"type":"Feature","properties":{"uuid":"b"},"geometry":{"type":"Point","coordinates":[1,2]}},
                {"type":"Feature","properties":{"uuid":"c"},"geometry":{"type":"MultiLineString","coordinates":[[[1,2]]]}}
                ],"truncated":false}""",
            )
        val ghosts = TripsJson.ghosts(body)
        assertEquals(1, ghosts.size)
        assertEquals("a", ghosts[0].uuid)
        assertEquals("Askjem", ghosts[0].name)
        assertEquals(1200.5, ghosts[0].distanceM!!, 0.0)
        assertEquals(listOf(listOf(LonLatPoint(10.0, 60.0), LonLatPoint(10.1, 60.1))), ghosts[0].lines)
        assertTrue(TripsJson.ghosts(null).isEmpty())
        assertTrue(TripsJson.ghosts(json("""{"features":3}""")).isEmpty())
    }

    @Test
    fun `the server heat fixture shares the path without joining its two parts`() {
        val trail = TripsJson.heat(serverAnswer("heat-lines"))!!.single()
        assertEquals(listOf("Pine", "Birch"), trail.walks.map { it.name })
        assertEquals(listOf(2, 2), trail.parts.map { it.n })
        assertEquals(listOf(3, 2), trail.parts.map { it.line.size })
        assertEquals(LonLatPoint(10.003, 60.001), trail.parts.first().line[1])
        assertTrue(trail.walks.first().lines === trail.walks.last().lines)
        assertEquals(1_766_138_400_000L, trail.walks.first().startedAtMs)
        assertEquals(482.02, trail.walks.first().distanceM!!, 0.01)
    }

    @Test
    fun `a malformed heat part cannot bridge a gap or open an unidentified walk`() {
        assertEquals(emptyList<HeatTrail>(), TripsJson.heat(json("""{"trails":[]}""")))
        assertNull(TripsJson.heat(json(heatJson(0))))
        assertNull(TripsJson.heat(json(heatJson(13))))
        assertNull(TripsJson.heat(json(heatJson().replace("[10,60]", "[10,60],null"))))
        assertNull(TripsJson.heat(json(heatJson().replace("[10,60]", "[10,91]"))))
        assertNull(TripsJson.heat(json(heatJson().replace("h1", ""))))
        assertNull(TripsJson.heat(json("""{"cells":{"lon":[],"lat":[],"n":[]}}""")))
        assertNull(TripsJson.heat(null))
    }

    @Test
    fun `too wide is a 422 that names bbox with out of range, nothing else`() {
        val wide = Reply(422, json("""{"message":"api.error.out_of_range","errors":{"bbox":["api.error.out_of_range"]}}"""))
        assertTrue(TripsJson.isTooWide(wide))
        assertFalse(TripsJson.isTooWide(Reply(422, json("""{"errors":{"bbox":["api.error.invalid"]}}"""))))
        assertFalse(TripsJson.isTooWide(Reply(500, json("""{"errors":{"bbox":["api.error.out_of_range"]}}"""))))
        assertFalse(TripsJson.isTooWide(Reply(0)))
    }

    @Test
    fun `a trip has its numbers, its owner and its track with the breaks marked`() {
        val trip =
            TripsJson.trip(
                json(
                    """{"trip":{"uuid":"u","name":"Tur","started_at_ms":9,"ended_at_ms":19,"access":"owner",
                    "totals":{"distance_m":812.5,"ascent_m":41,"duration_s":600}},
                    "track":{"count":4,"t":[1,2,3,4],"lat":[60,60.1,60.2,60.3],"lon":[10,10.1,10.2,10.3],"ele":[1,null,3,4],"starts":[2]}}""",
                ),
            )!!
        assertEquals("u", trip.uuid)
        assertEquals("owner", trip.access)
        assertEquals(812.5, trip.distanceM!!, 0.0)
        assertEquals(listOf(1.0, null, 3.0, 4.0), trip.track.ele)
        assertEquals(listOf(2), trip.track.starts)
        assertEquals(4, trip.track.lat.size)
        assertNull(TripsJson.trip(json("""{"trip":{"uuid":"u"},"track":{"lat":[1,2],"lon":[1]}}""")))
        assertNull(TripsJson.trip(json("""{"track":{"lat":[],"lon":[]}}""")))
    }

    @Test
    fun `the account's list keeps what the finder needs and marks a trip still recorded`() {
        val listed =
            TripsJson.listed(
                json(
                    """{"trips":[
                    {"uuid":"a","name":"A","started_at_ms":1,"ended_at_ms":2,"utc_offset_s":3600,"totals":{"distance_m":10}},
                    {"uuid":"b","started_at_ms":2,"totals":{"distance_m":5}},
                    {"started_at_ms":3}]}""",
                ),
            )
        assertEquals(listOf("a", "b"), listed.map { it.uuid })
        assertFalse(listed[0].running)
        assertTrue(listed[1].running)
        assertEquals(3600, listed[0].utcOffsetS)
        assertNull(listed[1].name)
    }

    @Test
    fun `an open trip that was last heard of ten minutes before the list was made is quiet since then`() {
        val open = { uuid: String, more: String -> """{"uuid":"$uuid","started_at_ms":1$more}""" }
        val listed =
            TripsJson.listed(
                json(
                    """{"server_time":"2026-12-23T12:00:00.000Z","trips":[
                    ${open("quiet", ""","updated_at":"2026-12-23T11:50:00.000Z"""")},
                    ${open("walking", ""","updated_at":"2026-12-23T11:50:00.001Z"""")},
                    ${open("ended", ""","ended_at_ms":2,"updated_at":"2026-12-23T10:30:00.000Z"""")},
                    ${open("unsaid", "")},
                    ${open("garbled", ""","updated_at":"yesterday"""")}]}""",
                ),
            )
        val quiet = listed.associate { it.uuid to it.quietSinceMs }
        assertEquals(
            java.time.Instant
                .parse("2026-12-23T11:50:00Z")
                .toEpochMilli(),
            quiet["quiet"],
        )
        assertEquals(listOf(null, null, null, null), listOf("walking", "ended", "unsaid", "garbled").map { quiet[it] })
        // An answer that does not say what time it is on the server says nothing of how long ago something was.
        assertNull(TripsJson.listed(json("""{"trips":[${open("a", ""","updated_at":"2020-01-01T00:00:00Z"""")}]}""")).single().quietSinceMs)
    }

    // ---- What a reader who is not the owner is told

    @Test
    fun `a trip read by a friend or a code carries the sharer, the file permission and the cut`() {
        val trip = TripsJson.trip(sharedTripBody("s1", access = "friend", owner = "Ola Nordmann", gpx = true, hide = 200))
        assertEquals("Ola Nordmann", trip?.ownerName)
        assertTrue(trip?.gpx == true)
        assertEquals(200, trip?.cutStartM)
        assertEquals(200, trip?.cutEndM)
        assertFalse(trip?.cutEmpty == true)
        assertEquals(true, TripsJson.trip(serverAnswer("shared-link-empty"))?.cutEmpty)
    }

    @Test
    fun `the owner's own read has no sharer, no file permission to speak of and no cut`() {
        val trip = TripsJson.trip(tripBody("t1"))
        assertNull(trip?.ownerName)
        assertFalse(trip?.gpx == true)
        assertEquals(0, trip?.cutStartM)
        assertFalse(trip?.cutEmpty == true)
    }

    @Test
    fun `an owner that is not an object, or a gpx that is not a boolean, is not believed`() {
        val body = tripBody("t1", access = "friend")
        val head = body.getJSONObject("trip")
        head.put("owner", "Ola")
        head.put("gpx", "yes")
        head.put("cut", "none")
        val trip = TripsJson.trip(body)
        assertNull(trip?.ownerName)
        assertFalse("only a true boolean allows the file", trip?.gpx == true)
        assertEquals(0, trip?.cutStartM)
    }

    @Test
    fun `the shared list keeps the sharer's name, the cut's length and whether it is new, and leaves out what it cannot use`() {
        val list =
            TripsJson.sharedListed(
                sharedBody(
                    sharedItem("s1", "Ola Nordmann", isNew = true),
                    sharedItem("s2", "Kari Hansen", isNew = false, name = null),
                    JSONObject("""{"uuid":"s3","started_at_ms":1,"owner":{"username":"x"}}"""),
                    JSONObject("""{"uuid":"s4","owner":{"name":"Per"}}"""),
                    JSONObject("""{"started_at_ms":1,"owner":{"name":"Per"}}"""),
                    JSONObject("""{"uuid":"s5","started_at_ms":1,"owner":"Per"}"""),
                ),
            )
        assertEquals(listOf("s1", "s2"), list.map { it.uuid })
        assertEquals(listOf("Ola Nordmann", "Kari Hansen"), list.map { it.owner })
        assertEquals(listOf(true, false), list.map { it.isNew })
        assertNull(list[1].name)
        assertEquals(3600, list[0].utcOffsetS)
        assertEquals(8123.4, list[0].distanceM ?: 0.0, 1e-6)
    }

    @Test
    fun `a shared trip with nothing left between its hidden ends is listed without a start or a length`() {
        val empty = TripsJson.sharedListed(serverAnswer("shared-list-empty")).single()
        assertEquals("MARI Eksempel", empty.owner)
        assertTrue(empty.isNew)
        assertEquals(null, empty.startedAtMs)
        assertNull("not 0 km", empty.distanceM)
    }

    @Test
    fun `a new trip is told of also where its row cannot be read`() {
        val unreadable = JSONObject("""{"uuid":"s4","owner":{"name":"Per"},"new":true}""")
        assertTrue(TripsJson.anyNew(sharedBody(sharedItem("s1", isNew = false), unreadable)))
        assertFalse(TripsJson.anyNew(sharedBody(sharedItem("s1", isNew = false))))
        assertFalse("only a true boolean", TripsJson.anyNew(sharedBody(JSONObject("""{"uuid":"s4","new":"yes"}"""))))
        assertFalse(TripsJson.anyNew(JSONObject("""{"trips":"none"}""")))
        assertFalse(TripsJson.anyNew(null))
    }

    @Test
    fun `an answer that is not a list is an empty one`() {
        assertEquals(emptyList<SharedListed>(), TripsJson.sharedListed(null))
        assertEquals(emptyList<SharedListed>(), TripsJson.sharedListed(JSONObject("""{"trips":"none"}""")))
    }
}
