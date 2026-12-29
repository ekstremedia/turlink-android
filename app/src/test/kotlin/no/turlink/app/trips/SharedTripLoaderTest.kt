package no.turlink.app.trips

import kotlinx.coroutines.test.runTest
import no.turlink.app.recording.Numbers
import no.turlink.app.sync.Reply
import no.turlink.app.ui.social.sharedProfile
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reading a share by its code with no account (R28, `docs/app-api.md`, "By link or view code"): a code that is dead is **one** state
 * whatever the server said and whatever the reason, the network's failure is another, and the code is checked before it is used.
 */
class SharedTripLoaderTest {
    private val api = FakeBrowseApi()
    private val loader = SharedTripLoader(api)
    private val code = "ExampleCode0000000000x"

    private fun ready(load: SharedLoad) = (load as SharedLoad.Ready).trip

    @Test
    fun `a live code gives the cut trip with the sharer, the hidden ends and the GPX permission`() =
        runTest {
            api.sharedReply = { Reply(200, sharedTripBody("u1", access = "link", owner = "Mari Berg", gpx = false, hide = 200)) }
            val shared = ready(loader.load(code))
            assertEquals("Mari Berg", shared.ownerName)
            assertEquals(200, shared.hideEndsM)
            assertEquals(false, shared.gpx)
            assertEquals(false, shared.tooShort)
            assertEquals(5, shared.trip.track.lon.size)
            assertEquals(listOf(code), api.sharedCodesAsked)
        }

    @Test
    fun `the page's height profile is smoothed by the points' times, a single dip taken out`() =
        runTest {
            val heights = listOf(100, 100, 100, 100, 100, 60, 100, 100, 100, 100, 100)
            api.sharedReply = {
                val body = sharedTripBody("u1", access = "link", points = heights.size)
                body.getJSONObject("track").put("ele", JSONArray(heights)).put("t", JSONArray(List(heights.size) { it * 5_000L }))
                Reply(200, body)
            }
            val track = ready(loader.load(code)).trip.track
            val profile = sharedProfile(track) as Numbers.Profile.Drawn
            assertEquals(List(heights.size) { 100.0 }, profile.samples)
            assertEquals("the track keeps what was recorded", 60.0, track.ele[5])
        }

    @Test
    fun `a trip with nothing left after the cut is too short, and one that hides nothing has no note`() =
        runTest {
            api.sharedReply = { Reply(200, sharedTripBody("u1", access = "link", hide = 2000, empty = true, points = 2)) }
            assertTrue(ready(loader.load(code)).tooShort)
            api.sharedReply = { Reply(200, sharedTripBody("u1", access = "link", hide = 0)) }
            assertEquals(0, ready(loader.load(code)).hideEndsM)
        }

    @Test
    fun `walking the same trip is offered only when the cut line has two points or more`() =
        runTest {
            api.sharedReply = { Reply(200, sharedTripBody("u1", access = "link", points = 5)) }
            assertTrue(ready(loader.load(code)).walkable)
            // A line of one point is not too short by the server's word (`cut.empty` false), but there is nothing to walk along.
            api.sharedReply = { Reply(200, sharedTripBody("u1", access = "link", points = 1)) }
            assertFalse(ready(loader.load(code)).walkable)
            api.sharedReply = { Reply(200, sharedTripBody("u1", access = "link", points = 0)) }
            assertFalse(ready(loader.load(code)).walkable)
            api.sharedReply = { Reply(200, sharedTripBody("u1", access = "link", hide = 2000, empty = true, points = 5)) }
            assertFalse("too short is not walkable either", ready(loader.load(code)).walkable)
        }

    @Test
    fun `the page says its profile is drawn from a simplified track only when the track has fewer points than the trip`() =
        runTest {
            fun withCount(count: Int?) =
                sharedTripBody("u1", access = "link", points = 5).also { body ->
                    if (count != null) body.getJSONObject("trip").getJSONObject("totals").put("point_count", count)
                }
            api.sharedReply = { Reply(200, withCount(2000)) }
            assertEquals(SimplifiedTrack(shown = 5, total = 2000), ready(loader.load(code)).simplified)
            api.sharedReply = { Reply(200, withCount(5)) }
            assertNull("every point is there", ready(loader.load(code)).simplified)
            api.sharedReply = { Reply(200, withCount(null)) }
            assertNull("the server did not say how many", ready(loader.load(code)).simplified)
        }

    @Test
    fun `a withdrawn, an expired, an unknown and an unfinished code are one and the same state`() =
        runTest {
            val deadReplies =
                listOf(
                    Reply(404),
                    Reply(404, JSONObject().put("message", "Not Found")),
                    Reply(404, JSONObject().put("message", "withdrawn").put("reason", "withdrawn")),
                    Reply(404, JSONObject().put("message", "expired").put("expired_at", "2026-12-01T00:00:00.000Z")),
                    Reply(404, JSONObject().put("message", "api.error.trip_running")),
                    Reply(410),
                    Reply(403, JSONObject().put("message", "forbidden")),
                )
            val states =
                deadReplies.map { reply ->
                    api.sharedReply = { reply }
                    loader.load(code)
                }
            states.forEach { assertSame(SharedLoad.Gone, it) }
        }

    @Test
    fun `a code that is not a code is gone without asking anything`() =
        runTest {
            listOf("", "short", code + "x", code.dropLast(1) + "-", "../shared/$code", "$code\n", code.dropLast(1) + "å").forEach {
                assertSame(it, SharedLoad.Gone, loader.load(it))
            }
            assertEquals(emptyList<String>(), api.sharedCodesAsked)
        }

    @Test
    fun `the limit, a server that is down and a lost network are not an answer about the code`() =
        runTest {
            listOf(Reply(429, JSONObject().put("message", "account.error.throttled")), Reply(500), Reply(503), Reply(0)).forEach { reply ->
                api.sharedReply = { reply }
                assertSame("${reply.status}", SharedLoad.Failed, loader.load(code))
            }
        }

    @Test
    fun `an answer that is not a trip is a failure, never a half shown trip`() =
        runTest {
            api.sharedReply = { Reply(200, JSONObject().put("hello", "world")) }
            assertSame(SharedLoad.Failed, loader.load(code))
            api.sharedReply = { Reply(200, null) }
            assertSame(SharedLoad.Failed, loader.load(code))
        }

    @Test
    fun `the GPX is the file where the share allows it, and a refusal or a dead code are their own answers`() =
        runTest {
            api.sharedGpxReply = { Reply(200, null, null, "<gpx/>") }
            assertEquals(SharedGpx.File("<gpx/>"), loader.gpx(code))
            api.sharedGpxReply = { Reply(403, JSONObject().put("message", "api.error.share_no_gpx")) }
            assertSame(SharedGpx.NotAllowed, loader.gpx(code))
            api.sharedGpxReply = { Reply(404) }
            assertSame(SharedGpx.Gone, loader.gpx(code))
            api.sharedGpxReply = { Reply(500) }
            assertSame(SharedGpx.Failed, loader.gpx(code))
            api.sharedGpxReply = { Reply(200, null, null, null) }
            assertSame("a success with no file is not a file", SharedGpx.Failed, loader.gpx(code))
            api.sharedCodesAsked.clear()
            assertSame(SharedGpx.Gone, loader.gpx("nope"))
            assertEquals(emptyList<String>(), api.sharedCodesAsked)
        }
}
