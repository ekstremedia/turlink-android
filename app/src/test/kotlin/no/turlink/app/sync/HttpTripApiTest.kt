package no.turlink.app.sync

import kotlinx.coroutines.runBlocking
import no.turlink.app.account.LoopbackHttpServer
import no.turlink.app.account.RecordedRequest
import no.turlink.app.account.ScriptedAnswer
import no.turlink.app.recording.Fix
import no.turlink.app.recording.LiveState
import no.turlink.app.recording.QueueEntry
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The wire format of [HttpTripApi] against `docs/app-api.md` ("Trips"): the real verbs, the bearer token, JSON bodies that carry only
 * the keys a fix has, and what a lost network or a redirect is. A loopback server answers what each test scripts, so the real
 * connection code is exercised (as in `HttpAccountApiTest`).
 */
class HttpTripApiTest {
    private val server = LoopbackHttpServer()
    private val api = HttpTripApi("${server.url}/api/", appVersion = "0.1.0")
    private val uuid = "5b8f6c1e-0a54-4c1e-9f5e-2a6b3d7c9e10"

    @After
    fun stopServer() = server.close()

    private fun answer(
        status: Int,
        body: String = "",
        headers: Map<String, String> = emptyMap(),
    ) {
        server.answer = ScriptedAnswer(status, body, headers)
    }

    private fun sent(): RecordedRequest = server.requests.single()

    @Test
    fun `creates the trip with a PUT of the start, the activity and the offset`() =
        runBlocking {
            answer(201, """{ "trip": { "uuid": "$uuid", "next_seq": 0 } }""")
            val reply = api.put("tok-1", uuid, 1_766_052_000_000, 3_600)
            assertEquals("PUT", sent().method)
            assertEquals("/api/trips/$uuid", sent().path)
            assertEquals("Bearer tok-1", sent().headers["authorization"])
            assertEquals("application/json", sent().headers["accept"])
            assertEquals("TurLink-Android/0.1.0", sent().headers["user-agent"])
            assertTrue(sent().headers["content-type"]!!.startsWith("application/json"))
            val body = JSONObject(sent().body)
            assertEquals(1_766_052_000_000, body.getLong("started_at_ms"))
            assertEquals("walking", body.getString("activity"))
            assertEquals(3_600, body.getInt("utc_offset_s"))
            assertEquals(201, reply.status)
            assertEquals(0, reply.body!!.getJSONObject("trip").getInt("next_seq"))
        }

    @Test
    fun `sends a numbered batch with only the keys each fix has`() =
        runBlocking {
            answer(200, """{ "next_seq": 2 }""")
            val bare = Fix(t = 1_766_052_001_000, lat = 60.5, lon = 10.25)
            val full =
                Fix(
                    t = 1_766_052_006_000,
                    lat = 60.51,
                    lon = 10.26,
                    ele = 120.5,
                    hAcc = 4.0,
                    vAcc = 6.0,
                    speed = 1.4,
                    bearing = 45.0,
                    compass = 50.0,
                    pressure = 1_002.5,
                    steps = 12,
                    battery = 80,
                    charging = false,
                    batteryTemp = 30.0,
                    netTransport = "cellular",
                    netMetered = true,
                    netRoaming = false,
                    netValidated = true,
                    netType = "4g",
                    netSignalDbm = -90,
                    detectedActivity = "walking",
                    satellites = 12,
                )
            val reply =
                api.points(
                    "tok-1",
                    uuid,
                    listOf(NumberedPoint(7, QueueEntry(0, bare)), NumberedPoint(8, QueueEntry(1, full, newSegment = true))),
                )
            assertEquals("POST", sent().method)
            assertEquals("/api/trips/$uuid/points", sent().path)
            val points = JSONObject(sent().body).getJSONArray("points")
            assertEquals(2, points.length())
            val first = points.getJSONObject(0)
            assertEquals(setOf("seq", "t", "lat", "lon"), first.keys().asSequence().toSet())
            assertEquals(7, first.getInt("seq"))
            assertFalse(first.has("new_segment"))
            val second = points.getJSONObject(1)
            assertEquals(
                setOf(
                    "seq",
                    "t",
                    "lat",
                    "lon",
                    "ele",
                    "h_acc",
                    "v_acc",
                    "speed",
                    "bearing",
                    "compass",
                    "pressure",
                    "steps",
                    "battery",
                    "charging",
                    "battery_temp",
                    "net_transport",
                    "net_metered",
                    "net_roaming",
                    "net_validated",
                    "net_type",
                    "net_signal_dbm",
                    "detected_activity",
                    "satellites",
                    "new_segment",
                ),
                second.keys().asSequence().toSet(),
            )
            assertEquals(8, second.getInt("seq"))
            assertEquals(true, second.getBoolean("new_segment"))
            assertEquals(false, second.getBoolean("charging"))
            assertEquals(2, reply.body!!.getInt("next_seq"))
        }

    @Test
    fun `a point never carries the number of the original it came from`() =
        runBlocking {
            answer(200, """{ "next_seq": 1 }""")
            api.points("tok-1", uuid, listOf(NumberedPoint(0, QueueEntry(41, Fix(t = 1_766_052_001_000, lat = 60.0, lon = 10.0)))))
            val point = JSONObject(sent().body).getJSONArray("points").getJSONObject(0)
            assertEquals(0, point.getInt("seq"))
            assertFalse(point.has("n"))
            assertFalse(sent().body.contains("41"))
        }

    @Test
    fun `PATCH trips only changes inclusion when the statistics switch is pressed`() =
        runBlocking {
            answer(200, """{"trip":{"in_stats":false}}""")
            api.countInStats("tok-1", uuid, false)
            assertEquals("PATCH", sent().method)
            assertEquals("/api/trips/$uuid", sent().path)
            assertEquals("Bearer tok-1", sent().headers["authorization"])
            assertEquals("""{"in_stats":false}""", sent().body)
        }

    @Test
    fun `ends the trip with a PATCH, and the typed name only when there is one`() =
        runBlocking {
            answer(200, """{ "trip": { "name": "Tur" } }""")
            api.end("tok-1", uuid, 1_766_055_600_000, "nn", "Mi tur")
            assertEquals("PATCH", sent().method)
            assertEquals("/api/trips/$uuid", sent().path)
            val named = JSONObject(sent().body)
            assertEquals(1_766_055_600_000, named.getLong("ended_at_ms"))
            assertEquals("nn", named.getString("lang"))
            assertEquals("Mi tur", named.getString("name"))

            server.requests.clear()
            api.end("tok-1", uuid, 1_766_055_600_000, "nb", null)
            assertFalse(JSONObject(sent().body).has("name"))
        }

    @Test
    fun `deletes a stretch by ranges and a whole trip by its uuid`() =
        runBlocking {
            answer(200, """{ "deleted": 3 }""")
            api.deletePoints("tok-1", uuid, "10-42,60-61")
            assertEquals("DELETE", sent().method)
            assertEquals("/api/trips/$uuid/points", sent().path)
            // The comma may go as `%2C`: the server decodes the query either way.
            // `revision=1` asks for the revision a shared walk's next batch is made on ("Live sharing and activity from the app").
            assertEquals("ranges=10-42,60-61&revision=1", java.net.URLDecoder.decode(sent().query, "UTF-8"))
            assertEquals("", sent().body)

            server.requests.clear()
            answer(204)
            val reply = api.deleteTrip("tok-1", uuid)
            assertEquals("DELETE", sent().method)
            assertEquals("/api/trips/$uuid", sent().path)
            assertEquals(204, reply.status)
            assertNull(reply.body)
        }

    @Test
    fun `an upload fence and its epoch travel in JSON independently of live sharing`() =
        runBlocking {
            answer(200, "{}")
            api.put("tok-1", uuid, 1_766_052_000_000, 3_600, fenceUpload = true)
            assertTrue(JSONObject(sent().body).getBoolean("fence_upload"))
            server.requests.clear()
            val entry = QueueEntry(0, Fix(t = 1_766_052_001_000, lat = 60.5, lon = 10.25))
            api.points("tok-1", uuid, listOf(NumberedPoint(0, entry)), uploadEpoch = 7)
            assertEquals(7, JSONObject(sent().body).getInt("upload_epoch"))
        }

    private val proof = ShareProof("s".repeat(43), "gen-1", "r4", nextSeq = 12, epoch = 3, version = "v2")

    private fun assertProof(body: JSONObject) {
        assertEquals("s".repeat(43), body.getString("live_secret"))
        assertEquals("gen-1", body.getString("generation"))
        assertEquals("r4", body.getString("revision"))
        assertEquals(12, body.getInt("next_seq"))
        assertEquals(3, body.getInt("epoch"))
        assertEquals("v2", body.getString("version"))
        assertTrue(body.getBoolean("share_from_start"))
    }

    @Test
    fun `a walk that may be shared sends its secret and asks for the revision, and its batches carry the proof`() =
        runBlocking {
            answer(201, """{ "trip": { "next_seq": 0 }, "revision": "r1", "generation": "gen-1" }""")
            api.put("tok-1", uuid, 1_766_052_000_000, 3_600, LivePut("secret-1"))
            assertEquals("revision=1", sent().query)
            assertEquals("secret-1", JSONObject(sent().body).getString("live_secret"))

            server.requests.clear()
            api.put("tok-1", uuid, 1_766_052_000_000, 3_600, LivePut(null))
            assertEquals("revision=1", sent().query)
            assertFalse(JSONObject(sent().body).has("live_secret"))

            val entry = QueueEntry(0, Fix(t = 1_766_052_001_000, lat = 60.5, lon = 10.25))
            server.requests.clear()
            answer(200, """{ "next_seq": 1, "revision": "r2" }""")
            api.points("tok-1", uuid, listOf(NumberedPoint(0, entry)), LiveBatch("secret-1", "r1", 4))
            val body = JSONObject(sent().body)
            assertEquals("secret-1", body.getString("live_secret"))
            assertEquals("r1", body.getString("live_revision"))
            assertEquals(4, body.getInt("live_epoch"))
            assertTrue(body.getBoolean("start_at_first_point"))

            // Not shared, only proved: no epoch. Not shareable: none of the three.
            server.requests.clear()
            api.points("tok-1", uuid, listOf(NumberedPoint(0, entry)), LiveBatch("secret-1", "r1", null))
            assertFalse(JSONObject(sent().body).has("live_epoch"))
            server.requests.clear()
            api.points("tok-1", uuid, listOf(NumberedPoint(0, entry)))
            val plain = JSONObject(sent().body)
            assertFalse(plain.has("live_secret") || plain.has("live_revision") || plain.has("live_epoch"))
        }

    @Test
    fun `the owner's state, confirmation, renewal and stop go to the walk's live routes`() =
        runBlocking {
            answer(200, "{}")
            api.liveState("tok-1", uuid)
            assertEquals("GET", sent().method)
            assertEquals("/api/trips/$uuid/live", sent().path)
            assertEquals("Bearer tok-1", sent().headers["authorization"])

            server.requests.clear()
            val selected = LiveChoice.Friends(listOf(7, 9), FriendSelection.SELECTED)
            api.liveConfirm("tok-1", uuid, proof, selected, eligible = "0-11", confirmation = "c-1")
            assertEquals("PUT", sent().method)
            assertEquals("/api/trips/$uuid/live", sent().path)
            val confirm = JSONObject(sent().body)
            assertProof(confirm)
            assertEquals("selected", confirm.getString("mode"))
            assertEquals("[7,9]", confirm.getJSONArray("friends").toString())
            assertEquals("0-11", confirm.getString("eligible"))
            assertEquals("c-1", confirm.getString("confirmation"))

            server.requests.clear()
            val all = LiveChoice.Friends(listOf(7), FriendSelection.ALL)
            api.liveConfirm("tok-1", uuid, proof, all, eligible = "-", confirmation = "c-2")
            assertEquals("all", JSONObject(sent().body).getString("mode"))
            assertEquals("-", JSONObject(sent().body).getString("eligible"))

            server.requests.clear()
            val online = LiveChoice.Friends(listOf(7, 9), FriendSelection.ONLINE)
            api.liveConfirm("tok-1", uuid, proof, online, eligible = "0-11", confirmation = "c-3")
            val snapshot = JSONObject(sent().body)
            assertEquals("online", snapshot.getString("mode"))
            assertEquals("[7,9]", snapshot.getJSONArray("friends").toString())
            assertFalse(snapshot.has("public_mask"))

            server.requests.clear()
            api.liveRenew("tok-1", uuid, proof, pulse = 5)
            assertEquals("POST", sent().method)
            assertEquals("/api/trips/$uuid/live/lease", sent().path)
            val renew = JSONObject(sent().body)
            assertProof(renew)
            assertEquals(5, renew.getInt("pulse"))

            server.requests.clear()
            answer(204)
            assertEquals(204, api.liveStop("tok-1", uuid, "gen-1", 3).status)
            assertEquals("DELETE", sent().method)
            assertEquals("/api/trips/$uuid/live", sent().path)
            val stop = JSONObject(sent().body)
            assertEquals("gen-1", stop.getString("generation"))
            assertEquals(3, stop.getInt("epoch"))
        }

    @Test
    fun `a protected link uses a distinct route and the password never travels with renewals`() =
        runBlocking {
            answer(200, "{}")
            listOf(null, "synthetic password").forEach { password ->
                server.requests.clear()
                api.liveConfirm("tok-1", uuid, proof, LiveChoice.Link(21, password), "0-11", "c-4")
                val suffix = if (password == null) "" else "/protected"
                assertEquals("PUT", sent().method)
                assertEquals("/api/trips/$uuid/live/public$suffix", sent().path)
                assertTrue(sent().query.isNullOrEmpty())
                assertEquals("Bearer tok-1", sent().headers["authorization"])
                val link = JSONObject(sent().body)
                assertProof(link)
                assertEquals(21, link.getInt("public_mask"))
                assertTrue(link.getBoolean("wait_for_contact"))
                assertEquals("0-11", link.getString("eligible"))
                assertEquals("c-4", link.getString("confirmation"))
                assertEquals(password, link.opt("password"))
                assertFalse(link.has("public_route") || link.has("friends"))
            }

            server.requests.clear()
            api.liveConfirm("tok-1", uuid, proof, LiveChoice.Link(1, null, "[[[1.0,2.0],[3.0,4.0]]]"), "0-11", "c-5")
            // A string that holds JSON, as the contract wants it.
            assertEquals("[[[1.0,2.0],[3.0,4.0]]]", JSONObject(sent().body).get("public_route"))

            server.requests.clear()
            val linkProof = ShareProof("s".repeat(43), "gen-1", "r4", 12, 3, "v2", publicMask = 3)
            api.liveRenew("tok-1", uuid, linkProof, pulse = 6)
            val renew = JSONObject(sent().body)
            assertProof(renew)
            assertEquals(3, renew.getInt("public_mask"))
            assertEquals(6, renew.getInt("pulse"))
            assertFalse(renew.has("password"))
        }

    @Test
    fun `a secret is in no description of what carries it`() {
        val secret = "s".repeat(43)
        val told =
            listOf(
                LivePut(secret),
                LiveBatch(secret, "r1", 1),
                proof,
                LiveState(secret = secret),
                LiveChoice.Link(3, secret, secret),
                Reply(200, JSONObject().put("public_short_code", secret)),
            ).joinToString()
        assertFalse(told, told.contains(secret))
    }

    @Test
    fun `lists trips a hundred at a time, with since and a cursor when given`() =
        runBlocking {
            answer(200, """{ "trips": [], "server_time": "2026-12-18T10:00:00Z" }""")
            api.list("tok-1", null, null)
            assertEquals("GET", sent().method)
            assertEquals("/api/trips", sent().path)
            assertEquals("limit=100", sent().query)

            server.requests.clear()
            api.list("tok-1", "2026-12-18T10:00:00Z", "abc")
            assertTrue(sent().query.startsWith("limit=100&since=2026-12-18T10%3A00%3A00Z"))
            assertTrue(sent().query.endsWith("&cursor=abc"))
        }

    @Test
    fun `a cut names the ends that moved and says null for one that did not`() =
        runBlocking {
            answer(200, """{ "trip": { "uuid": "$uuid" } }""")
            api.trimTrack("tok-1", uuid)
            assertEquals("GET", sent().method)
            assertEquals("fields=seq%2Cspeed", sent().query)
            server.requests.clear()
            api.trim("tok-1", uuid, 40, null)
            assertEquals("POST", sent().method)
            assertEquals("/api/trips/$uuid/trim", sent().path)
            val ends = org.json.JSONObject(sent().body)
            assertEquals(40, ends.getInt("from_seq"))
            assertTrue(ends.has("to_seq") && ends.isNull("to_seq"))
            server.requests.clear()
            api.summary("tok-1", uuid)
            assertEquals("max_points=2", sent().query)
        }

    @Test
    fun `asks for a trip's points as they were before the corrections`() =
        runBlocking {
            answer(200, """{ "track": { "seq": [0], "lat": [60.0], "lon": [10.0] } }""")
            assertEquals(200, api.originalTrack("tok-1", uuid).status)
            assertEquals("/api/trips/$uuid/corrections", sent().path)
            assertEquals("original=1", sent().query)
        }

    @Test
    fun `asks for a trip's points with their seq`() =
        runBlocking {
            answer(200, """{ "track": { "seq": [0, 1], "lat": [60.0, 60.1], "lon": [10.0, 10.1] } }""")
            val reply = api.seqTrack("tok-1", uuid)
            assertEquals("GET", sent().method)
            assertEquals("/api/trips/$uuid", sent().path)
            assertEquals("fields=seq", sent().query)
            assertEquals(
                2,
                reply.body!!
                    .getJSONObject("track")
                    .getJSONArray("seq")
                    .length(),
            )
        }

    @Test
    fun `asks for every position that is still stored of a corrected trip`() =
        runBlocking {
            answer(200, """{ "track": { "seq": [0, 1, 1], "lat": [60.0, 60.1, 60.2], "lon": [10.0, 10.1, 10.2] } }""")
            assertEquals(200, api.storedTrack("tok-1", uuid).status)
            assertEquals("GET", sent().method)
            assertEquals("/api/trips/$uuid/corrections", sent().path)
            assertEquals("cleanup=1", sent().query)
        }

    @Test
    fun `reads a refusal's text key and a 429's Retry-After`() =
        runBlocking {
            answer(429, """{ "message": "api.error.too_many_requests" }""", mapOf("Retry-After" to "37"))
            val reply = api.points("tok-1", uuid, emptyList())
            assertEquals(429, reply.status)
            assertEquals("api.error.too_many_requests", reply.message)
            assertEquals(37L, reply.retryAfterS)
        }

    @Test
    fun `the 401 of a deleted account is told from a plain one by its key`() =
        runBlocking {
            answer(401, """{ "message": "api.error.account_deleted" }""")
            assertEquals(Uploader.ACCOUNT_DELETED, api.deleteTrip("tok-1", uuid).message)
            answer(401, """{ "message": "api.error.unauthenticated" }""")
            assertEquals("api.error.unauthenticated", api.deleteTrip("tok-1", uuid).message)
        }

    @Test
    fun `an answer that is not JSON is its status and no body`() =
        runBlocking {
            answer(502, "<html>Bad gateway</html>")
            val reply = api.put("tok-1", uuid, 1_766_052_000_000, 0)
            assertEquals(502, reply.status)
            assertNull(reply.body)
            assertNull(reply.message)
        }

    @Test
    fun `a connection that drops after the request was sent is no answer, and is not sent a second time`() =
        runBlocking {
            server.answer = ScriptedAnswer(200, reset = true)
            val reply = api.points("tok-1", uuid, emptyList())
            assertEquals(0, reply.status)
            assertEquals(1, server.requests.size)
        }

    @Test
    fun `a host that is not there is no answer`() =
        runBlocking {
            val closed = LoopbackHttpServer()
            val url = closed.url
            closed.close()
            assertEquals(0, HttpTripApi("$url/api", "0.1.0").put("tok-1", uuid, 1_766_052_000_000, 0).status)
        }

    @Test
    fun `a redirect is not followed, so the token goes nowhere else`() =
        runBlocking {
            answer(302, headers = mapOf("Location" to "${server.url}/elsewhere"))
            val reply = api.deleteTrip("tok-1", uuid)
            assertEquals(302, reply.status)
            assertEquals(1, server.requests.size)
        }

    @Test
    fun `the token is not in the reply's text and the login hides it`() {
        val login = Login("tl_secret-token", "a1")
        assertFalse(login.toString().contains("tl_secret-token"))
        assertTrue(login.toString().contains("a1"))
    }
}
