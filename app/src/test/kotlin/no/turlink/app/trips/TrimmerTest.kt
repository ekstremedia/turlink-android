package no.turlink.app.trips

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import no.turlink.app.recording.Walk
import no.turlink.app.sync.Login
import no.turlink.app.sync.Reply
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

/** "Trim turen" (R44): what is asked of the server, and what is said when it cuts, refuses or does not answer. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TrimmerTest {
    private class Deps : TrimDeps {
        var login: Login? = Login("tok", "a1")
        var track: () -> Reply = { Reply(200, track(0..20)) }
        var trim: suspend () -> Reply = { Reply(200, JSONObject("""{"trip":{"uuid":"u1","name":"after"}}""")) }
        var walk: Walk? = null
        val asked = mutableListOf<Pair<Int?, Int?>>()
        val followed = mutableListOf<String?>()
        val names = mutableListOf<String?>()
        val changed = mutableListOf<String>()
        var looked = 0

        override suspend fun login() = login

        override suspend fun track(
            token: String,
            uuid: String,
        ) = track.invoke()

        override suspend fun trim(
            token: String,
            uuid: String,
            fromSeq: Int?,
            toSeq: Int?,
        ): Reply {
            asked += fromSeq to toSeq
            return trim.invoke()
        }

        /** When set, the device's database cannot be opened. */
        var unreadable = false

        override suspend fun walk(uuid: String) = if (unreadable) throw IOException("unable to open the database file") else walk

        override suspend fun follow(
            walk: Walk,
            summary: JSONObject?,
        ): Boolean {
            followed += summary?.optString("name")
            names += walk.name
            return false
        }

        override suspend fun changed(uuid: String) {
            changed += uuid
        }

        override suspend fun lookAgain() {
            looked++
        }
    }

    private val deps = Deps()
    private val said = mutableListOf<TrimSaid>()

    private fun trimmer(test: suspend TestScope.(Trimmer) -> Unit) =
        runTest(UnconfinedTestDispatcher()) {
            test(Trimmer(deps, backgroundScope, { said += it }, UnconfinedTestDispatcher(testScheduler)))
        }

    private val sent = Walk("u1", "a1", 0, endedAtMs = 1, running = false, created = true, endSent = true)

    private fun Trimmer.cutEnd(at: Int) {
        move(TrimEnds.End.TO, at)
        ask(true)
        save()
    }

    @Test
    fun `it opens uncut with the whole trip kept, and cannot be saved before a handle is moved`() =
        trimmer {
            it.open("u1")
            val open = it.state.value!!
            assertEquals(TrimEnds(), open.ends)
            assertEquals(400.0, open.losses!!.kept.distanceM, 1.0)
            assertFalse(open.maySave)
            it.move(TrimEnds.End.FROM, 5)
            assertTrue(it.state.value!!.maySave)
            it.move(TrimEnds.End.FROM, 0)
            assertFalse(it.state.value!!.maySave)
        }

    @Test
    fun `an end that was not moved is sent as none, the other by the server's own number`() =
        trimmer {
            it.open("u1")
            it.cutEnd(12)
            assertEquals(listOf<Pair<Int?, Int?>>(null to 120), deps.asked)
            assertEquals(listOf(TrimSaid.SAVED), said)
            assertEquals(listOf("u1"), deps.changed)
            assertNull(it.state.value)
        }

    @Test
    fun `this device's copy follows what the server says, before a cut and after it`() =
        trimmer {
            deps.walk = sent
            it.open("u1")
            assertTrue(it.state.value!!.keptHere)
            it.cutEnd(12)
            assertEquals(listOf<String?>("before", "after"), deps.followed)
        }

    /** What is followed is an answer, and a name given here while it was on its way is newer ([no.turlink.app.recording.CutFollower]). */
    @Test
    fun `this device's copy is the one from before the server was asked`() =
        trimmer {
            deps.walk = sent.copy(name = "first")
            deps.track = {
                deps.walk = sent.copy(name = "given meanwhile")
                Reply(200, track(0..20))
            }
            it.open("u1")
            deps.trim = { Reply(0) }
            it.cutEnd(12)
            deps.walk = sent.copy(name = "first")
            it.retry()
            assertEquals(listOf<String?>("first", "first"), deps.names)
        }

    @Test
    fun `a walk with points still to send is not cut, and the server is not asked`() =
        trimmer {
            it.open("u1")
            deps.walk = sent.copy(endSent = false)
            it.cutEnd(12)
            assertEquals(emptyList<Any>(), deps.asked)
            assertEquals(TrimProblem.REFUSED, it.state.value!!.problem)
        }

    @Test
    fun `a refusal says so, keeps the ends, and goes when a handle is moved`() =
        trimmer {
            deps.trim = { Reply(422, JSONObject("""{"message":"api.error.trip_trim_too_short"}""")) }
            it.open("u1")
            it.cutEnd(12)
            val refused = it.state.value!!
            assertEquals(TrimProblem.REFUSED, refused.problem)
            assertEquals(TrimEnds(to = 12), refused.ends)
            assertFalse(refused.busy)
            assertEquals(emptyList<String>(), deps.changed)
            it.move(TrimEnds.End.TO, 13)
            assertNull(it.state.value!!.problem)
        }

    @Test
    fun `no answer may be a cut, and trying again reads the server's track to find out`() =
        trimmer {
            for (status in listOf(0, 500, 503)) {
                deps.trim = { Reply(status) }
                deps.track = { Reply(200, track(0..20)) }
                it.open("u1")
                it.cutEnd(12)
                assertEquals(TrimProblem.UNKNOWN, it.state.value!!.problem)
                // Another cut on top of one that may have been made is not offered.
                assertFalse(it.state.value!!.maySave)
                it.retry()
                // The whole track is there still: not cut, and it can be saved again.
                assertEquals(TrimProblem.REFUSED, it.state.value!!.problem)
                assertTrue(it.state.value!!.maySave)
                it.cancel()
            }
            assertEquals(emptyList<TrimSaid>(), said)
            it.open("u1")
            it.cutEnd(12)
            deps.track = { Reply(200, track(0..12)) }
            it.retry()
            assertEquals(listOf(TrimSaid.SAVED), said)
            assertNull(it.state.value)
        }

    @Test
    fun `left with no answer, the list of trips is read to find out`() =
        trimmer {
            deps.trim = { Reply(0) }
            it.open("u1")
            it.cutEnd(12)
            it.cancel()
            assertEquals(1, deps.looked)
            assertEquals(listOf("u1"), deps.changed)
        }

    @Test
    fun `while the server is asked Cancel does nothing, and closing the review leaves the cut to go on`() =
        trimmer {
            val answer = CompletableDeferred<Reply>()
            deps.trim = { answer.await() }
            it.open("u1")
            it.cutEnd(12)
            it.cancel()
            it.move(TrimEnds.End.TO, 3)
            assertEquals(TrimEnds(to = 12), it.state.value!!.ends)
            it.close()
            assertNull(it.state.value)
            answer.complete(Reply(0))
            assertEquals(listOf(TrimSaid.UNKNOWN), said)
            assertEquals(1, deps.looked)
        }

    @Test
    fun `another account hears nothing of a cut the one before asked for`() =
        trimmer {
            val answer = CompletableDeferred<Reply>()
            deps.trim = { answer.await() }
            it.open("u1")
            it.cutEnd(12)
            it.drop()
            answer.complete(Reply(200, JSONObject("""{"trip":{}}""")))
            assertEquals(emptyList<TrimSaid>(), said)
            assertEquals(emptyList<String>(), deps.changed)
        }

    @Test
    fun `what is not the account's own ended trip is not opened`() =
        trimmer {
            val bodies =
                listOf(
                    track(0..20).apply { getJSONObject("trip").put("access", "friend") },
                    track(0..20).apply { getJSONObject("trip").remove("ended_at_ms") },
                    track(0..20).apply { getJSONObject("track").remove("seq") },
                    track(0..0),
                )
            bodies.forEach { body ->
                deps.track = { Reply(200, body) }
                it.open("u1")
                assertNull(it.state.value)
            }
            deps.track = { Reply(0) }
            it.open("u1")
            assertEquals(List(5) { TrimSaid.NOT_OPENED }, said)
        }

    @Test
    fun `with a storage that cannot be read nothing is cut, and nothing goes on waiting`() =
        trimmer {
            deps.walk = sent
            deps.unreadable = true
            it.open("u1")
            assertNotNull("the server's track is there to look at", it.state.value!!.subject)
            it.cutEnd(12)
            assertEquals(TrimProblem.REFUSED, it.state.value!!.problem)
            assertEquals("nothing was asked of the server", emptyList<Any>(), deps.asked)

            deps.unreadable = false
            deps.trim = { Reply(0) }
            it.cutEnd(13)
            deps.unreadable = true
            it.retry()
            assertFalse(it.state.value!!.busy)
        }

    @Test
    fun `opened from the offer, the end stands where the drive begins and nothing is saved`() =
        trimmer {
            deps.track = { Reply(200, track(0..120, driveFrom = 80)) }
            it.open("u1")
            assertEquals(TrimEnds(), it.state.value!!.ends)
            it.cancel()
            it.open("u1", suggest = true)
            assertEquals(TrimEnds(to = 80), it.state.value!!.ends)
            assertNotNull(it.state.value!!.losses)
            assertEquals(emptyList<Any>(), deps.asked)
        }

    private companion object {
        /** A walk of 20 m each 10 s, numbered by tens, with a drive of 150 m each 10 s from [driveFrom]. Made up. */
        fun track(
            fixes: IntRange,
            driveFrom: Int = Int.MAX_VALUE,
        ): JSONObject {
            fun metres(i: Int) = 20.0 * minOf(i, driveFrom) + 150.0 * maxOf(0, i - driveFrom)

            fun row(value: (Int) -> Any) = fixes.joinToString(",", "[", "]") { value(it).toString() }
            return JSONObject(
                """{"trip":{"uuid":"u1","name":"before","access":"owner","started_at_ms":0,"ended_at_ms":${fixes.last * 10_000L}},
                "track":{"lat":${row { 60 + metres(it) / 111_195 }},"lon":${row { 10.0 }},"ele":${row { 100 }},"starts":[0],
                "t":${row { it * 10_000L }},"seq":${row { it * 10 }},"speed":${row { "null" }}}}""",
            )
        }
    }
}
