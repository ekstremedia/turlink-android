package no.turlink.app.social

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners
import no.turlink.app.sync.Login
import no.turlink.app.sync.Reply
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/**
 * The rules for friends' walks (`docs/app-api.md`, "Friends' walks"; `docs/map-screen.md`, "As built on Android (friends' live
 * walks)", D70), with a fake server, virtual time and made-up places: when `GET live` and `GET live/{uuid}` are asked, how long
 * what they answer may be shown, what makes it go, and when the map is taken to a friend (R46).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LiveFriendsTest {
    private val api = FakeLiveApi()
    private val account = Owners.account(1)
    private var login: Login? = Login("tok", account)
    private var recording: Boolean? = false
    private val refused = mutableListOf<Pair<Owner, Boolean>>()
    private val framed = mutableListOf<List<LatLon>>()
    private var released = 0

    private val deps =
        object : LiveDeps {
            override val api get() = this@LiveFriendsTest.api

            override suspend fun login() = this@LiveFriendsTest.login

            override suspend fun recording() = this@LiveFriendsTest.recording

            override fun refused(
                owner: Owner,
                accountDeleted: Boolean,
            ) {
                refused += owner to accountDeleted
            }

            override fun releaseFollow() {
                released++
            }

            override fun frame(points: List<LatLon>) {
                framed += points
            }
        }

    private fun TestScope.model(parsing: CoroutineContext = EmptyCoroutineContext) =
        LiveFriends(backgroundScope, deps, clock = { testScheduler.currentTime }, parsing = parsing)

    /** A signed-in person with the map in front, after the first read. */
    private fun TestScope.shown(): LiveFriends {
        val model = model()
        model.setOwner(account)
        model.setFree(true)
        model.use(true)
        runCurrent()
        return model
    }

    private fun TestScope.after(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    private val lists get() = api.calls.count { it == "list" }

    @Test
    fun `the list is asked at once, then every ten seconds`() =
        runTest {
            shown()
            assertEquals(1, lists)
            after(9_999)
            assertEquals(1, lists)
            after(1)
            assertEquals(2, lists)
            after(10_000)
            assertEquals(3, lists)
        }

    @Test
    fun `nothing is asked out of sight, by a guest, offline or while a walk is recorded or cannot be told`() =
        runTest {
            val model = model()
            model.use(true)
            after(30_000)
            assertEquals("a guest", emptyList<String>(), api.calls)

            model.setOwner(account)
            model.use(false)
            after(30_000)
            assertEquals("out of sight", emptyList<String>(), api.calls)

            model.setOnline(false)
            model.use(true)
            after(30_000)
            assertEquals("offline", emptyList<String>(), api.calls)

            model.setRecording(true)
            model.setOnline(true)
            after(30_000)
            assertEquals("recording", emptyList<String>(), api.calls)

            // A walk kept from before a restart is not in the recorder yet, and an unreadable device counts as one.
            recording = true
            model.setRecording(false)
            after(30_000)
            recording = null
            after(30_000)
            assertEquals(emptyList<String>(), api.calls)

            recording = false
            after(10_000)
            assertEquals("list", api.calls.first())
        }

    @Test
    fun `a walk shows with its name, and the first one's trail is previewed without moving the map`() =
        runTest {
            val model = shown()
            val state = model.state.value
            assertEquals(listOf("Kari Eksempel 1"), state.walks.map { it.name })
            assertEquals(listOf("list", "walk ${liveUuid(1)}"), api.calls)
            assertEquals(
                3,
                state.trail!!
                    .lines
                    .single()
                    .size,
            )
            assertNull("no card is opened by itself", state.focused)
            assertEquals(emptyList<Any>(), framed)
        }

    @Test
    fun `changes are asked only when the trail that is drawn has moved on`() =
        runTest {
            val model = shown()
            after(10_000)
            assertEquals("the same version: the list alone", listOf("list", "walk ${liveUuid(1)}", "list"), api.calls)

            val moved = liveWalk(version = 2, lon = 8.31)
            api.list = { liveList(moved) }
            api.news = { liveDetail(moved, listOf(liveChunk(listOf(8.30 to 61.63, 8.31 to 61.63), join = true)), reset = false) }
            after(10_000)
            assertEquals("changes ${liveUuid(1)} 1 1", api.calls.last())
            assertEquals(
                5,
                model.state.value.trail!!
                    .lines
                    .single()
                    .size,
            )
        }

    @Test
    fun `a walk is shown no longer than the lease, counted from when it was asked for`() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            api.listGate = gate
            // No visible position, so no trail is read, which would be a lease of its own.
            api.list = { liveList(liveWalk(age = null)) }
            val model = shown()
            after(5_000)
            gate.complete(Unit)
            runCurrent()
            assertEquals(1, model.state.value.walks.size)
            // Later reads get no answer for now, so nothing renews the lease.
            api.listGate = CompletableDeferred()
            after(24_999)
            assertEquals("25 s after a 5 s wait is within the 30 s", 1, model.state.value.walks.size)
            after(1)
            assertEquals(emptyList<LiveWalk>(), model.state.value.walks)
        }

    @Test
    fun `an answer that arrives after its own lease shows nothing`() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            api.listGate = gate
            val model = shown()
            after(31_000)
            gate.complete(Unit)
            runCurrent()
            assertEquals(emptyList<LiveWalk>(), model.state.value.walks)
            assertEquals("nor is its trail asked for", listOf("list"), api.calls)
        }

    @Test
    fun `a walk gone from the list goes at once, its trail and card with it`() =
        runTest {
            val model = shown()
            model.pick(liveSource(1))
            api.list = { liveList() }
            after(10_000)
            val state = model.state.value
            assertEquals(emptyList<LiveWalk>(), state.walks)
            assertNull(state.trail)
            assertNull(state.focused)
            assertFalse(state.failed)
        }

    @Test
    fun `a trail answered 404 takes its walk with it, and the others stay`() =
        runTest {
            api.list = { liveList(liveWalk(1), liveWalk(2)) }
            api.detail = { Reply(404) }
            val model = shown()
            assertEquals(
                listOf(liveSource(2)),
                model.state.value.walks
                    .map { it.grant.source },
            )
        }

    @Test
    fun `a 401 removes everything, says so once and asks no more with that login`() =
        runTest {
            api.list = { liveList(liveWalk(1), liveWalk(2)) }
            val model = shown()
            model.hide(liveSource(2))
            assertTrue(
                "something to lose",
                model.state.value.walks
                    .isNotEmpty() &&
                    model.state.value.trail != null,
            )
            api.list = { Reply(401, JSONObject().put("message", "api.error.account_deleted")) }
            after(10_000)
            val state = model.state.value
            assertEquals(emptyList<LiveWalk>(), state.walks)
            assertNull(state.trail)
            assertEquals(emptyMap<String, LiveGrant>(), state.hidden)
            assertEquals(listOf(account to true), refused)
            val asked = api.calls.size
            after(60_000)
            assertEquals(asked, api.calls.size)
        }

    @Test
    fun `a failed read clears what is shown and a 429 holds the reads back`() =
        runTest {
            val model = shown()
            api.list = { Reply(429, retryAfterS = 45) }
            after(10_000)
            assertEquals(emptyList<LiveWalk>(), model.state.value.walks)
            assertNull(model.state.value.trail)
            assertTrue(model.state.value.failed)

            val asked = lists
            api.list = { liveList(liveWalk()) }
            model.retry()
            after(44_000)
            assertEquals("nothing within Retry-After, not even on Try again", asked, lists)
            after(1_000)
            assertEquals(asked + 1, lists)
            assertFalse(model.state.value.failed)
        }

    /** What the person sees of a friend they follow: the dots, the trail that is drawn, the card that is open, and that it failed. */
    private fun LiveFriends.seen() = listOf(onMap(), drawn(), card, state.value.failed)

    @Test
    fun `one lost answer takes nobody off the map, and the list is asked again after 1 s and 2 s`() =
        runTest {
            listOf(Reply(0), Reply(503)).forEach { lost ->
                val model = secondPicked()
                val before = model.seen()
                assertEquals(listOf(listOf(liveSource(1), liveSource(2)), liveSource(2), liveSource(2), false), before)

                api.list = { lost }
                after(10_000)
                val asked = lists
                assertEquals("lost once", before, model.seen())
                after(1_000)
                assertEquals("lost twice", before, model.seen())
                assertEquals(asked + 1, lists)
                api.list = { liveList(liveWalk(1), liveWalk(2)) }
                after(2_000)
                assertEquals("and answered at last", before, model.seen())
                assertEquals(asked + 2, lists)
                model.use(false)
            }
        }

    @Test
    fun `friends leave the map when the two quick tries are lost too, and come back with the next answer`() =
        runTest {
            val model = secondPicked()
            val cuts = model.state.value.cuts
            api.list = { Reply(0) }
            after(12_999)
            assertEquals(listOf(liveSource(1), liveSource(2)), model.onMap())
            after(1)
            assertEquals(listOf(emptyList<String>(), null, null, true), model.seen())
            assertEquals("they fade, as what is withdrawn does", cuts, model.state.value.cuts)

            api.list = { liveList(liveWalk(1), liveWalk(2)) }
            after(10_000)
            assertEquals(listOf(liveSource(1), liveSource(2)), model.onMap())
            assertFalse(model.state.value.failed)
        }

    @Test
    fun `a lost answer never keeps a friend longer than the lease`() =
        runTest {
            // 11 s are left of the lease when the answer to the next list is lost.
            api.list = { liveList(liveWalk(age = null, lease = 11_000)) }
            val model = shown()
            api.list = { Reply(0) }
            after(10_999)
            assertEquals(listOf(liveSource(1)), model.onMap())
            after(1)
            assertEquals(emptyList<String>(), model.onMap())
        }

    @Test
    fun `an answer that is no lost one still takes the friends off at once`() =
        runTest {
            listOf(Reply(429, retryAfterS = 45), Reply(404), Reply(200)).forEach { answer ->
                api.list = { liveList(liveWalk()) }
                val model = shown()
                assertEquals(listOf(liveSource(1)), model.onMap())
                api.list = { answer }
                after(10_000)
                assertEquals("${answer.status}", emptyList<String>(), model.onMap())
                assertTrue("${answer.status}", model.state.value.failed)
                model.use(false)
            }
        }

    @Test
    fun `with nobody on the map a lost answer is said at once`() =
        runTest {
            api.list = { Reply(0) }
            assertTrue(shown().state.value.failed)
        }

    @Test
    fun `another account or a log out between the tries takes the friends at once`() =
        runTest {
            listOf<Pair<String, (LiveFriends) -> Unit>>(
                "another account" to {
                    login = Login("tok-2", Owners.account(2))
                    it.setOwner(Owners.account(2))
                },
                "a log out" to {
                    login = null
                    it.setOwner(Owners.GUEST)
                },
            ).forEach { (what, change) ->
                login = Login("tok", account)
                api.list = { liveList(liveWalk()) }
                val model = shown()
                api.list = { Reply(0) }
                after(10_000)
                assertEquals(what, listOf(liveSource(1)), model.onMap())
                change(model)
                assertEquals(what, emptyList<String>(), model.onMap())
                after(3_000)
                assertEquals("$what, also after the tries", emptyList<String>(), model.onMap())
                model.use(false)
            }
        }

    @Test
    fun `a press on Show outlives a lost answer and is given up with the friends`() =
        runTest {
            val model = secondPicked()
            api.list = { Reply(0) }
            val held = backgroundScope.async { model.show(liveSource(1)) }
            runCurrent()
            assertFalse(held.isCompleted)
            api.list = { liveList(liveWalk(1), liveWalk(2)) }
            after(1_000)
            assertTrue(held.await())
            assertEquals(1, framed.size)

            api.list = { Reply(0) }
            val lost = backgroundScope.async { model.show(liveSource(1)) }
            after(2_999)
            assertFalse(lost.isCompleted)
            after(1)
            assertFalse(lost.await())
            assertEquals(1, framed.size)
        }

    @Test
    fun `the two reads stay under sixty a minute however often the person presses`() =
        runTest {
            var version = 1L
            api.list = { liveList(liveWalk(version = version++)) }
            api.news = { liveDetail(liveWalk(version = version - 1), emptyList(), reset = true) }
            val model = shown()
            repeat(200) {
                model.retry()
                runCurrent()
            }
            assertTrue("sent ${api.calls.size}", api.calls.size <= LIVE_READS_A_MINUTE)
            val asked = api.calls.size
            after(60_000)
            assertTrue("and go on in the next minute", api.calls.size > asked)
        }

    @Test
    fun `out of sight everything with a place goes at once, and what was hidden is remembered`() =
        runTest {
            api.list = { liveList(liveWalk(1), liveWalk(2)) }
            val model = shown()
            model.pick(liveSource(1))
            model.hide(liveSource(2))
            model.use(false)
            val gone = model.state.value
            assertEquals(emptyList<LiveWalk>(), gone.walks)
            assertNull(gone.trail)
            assertNull(gone.focused)
            assertEquals(setOf(liveSource(2)), gone.hidden.keys)

            val asked = api.calls.size
            after(60_000)
            assertEquals("nothing is asked out of sight", asked, api.calls.size)

            model.use(true)
            runCurrent()
            assertEquals(
                listOf(liveSource(1)),
                model.state.value.walks
                    .map { it.grant.source },
            )
        }

    @Test
    fun `an answer on its way when the map goes out of sight is not kept`() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            api.listGate = gate
            val model = shown()
            model.use(false)
            gate.complete(Unit)
            runCurrent()
            assertEquals(emptyList<LiveWalk>(), model.state.value.walks)
            assertEquals(listOf("list"), api.calls)
        }

    @Test
    fun `another account forgets what was read, hidden and selected`() =
        runTest {
            val model = shown()
            model.hide(liveSource(1))
            login = Login("tok-2", Owners.account(2))
            api.list = { liveList(liveWalk(1)) }
            model.setOwner(Owners.account(2))
            runCurrent()
            assertEquals(emptyMap<String, LiveGrant>(), model.state.value.hidden)
            assertEquals(1, model.state.value.walks.size)

            model.setOwner(Owners.GUEST)
            assertEquals(LiveState(canShow = true, cuts = model.state.value.cuts), model.state.value)
        }

    @Test
    fun `a login that is not this owner's asks nothing`() =
        runTest {
            login = Login("tok-old", Owners.account(9))
            shown()
            after(30_000)
            assertEquals(emptyList<String>(), api.calls)
        }

    @Test
    fun `recording puts the friends away`() =
        runTest {
            val model = shown()
            model.setRecording(true)
            assertEquals(emptyList<LiveWalk>(), model.state.value.walks)
            assertNull(model.state.value.trail)
        }

    @Test
    fun `an ended friendship takes everything off at once and reads anew`() =
        runTest {
            val model = shown()
            api.list = { liveList() }
            model.reload()
            assertEquals(emptyList<LiveWalk>(), model.state.value.walks)
            assertNull(model.state.value.trail)
            runCurrent()
            assertEquals(2, lists)
        }

    @Test
    fun `a hidden walk stays hidden through the friend's new consent, and Show brings it back`() =
        runTest {
            val model = shown()
            model.hide(liveSource(1))
            assertEquals(emptyList<LiveWalk>(), model.state.value.walks)

            api.list = { liveList(liveWalk(epoch = 2)) }
            api.detail = { liveDetail(liveWalk(epoch = 2)) }
            after(20_000)
            assertEquals(emptyList<LiveWalk>(), model.state.value.walks)
            assertEquals(
                2L,
                model.state.value.hidden
                    .getValue(liveSource(1))
                    .epoch,
            )

            val shown = backgroundScope.async { model.show(liveSource(1)) }
            runCurrent()
            assertTrue(shown.await())
            assertEquals(
                listOf(liveSource(1)),
                model.state.value.walks
                    .map { it.grant.source },
            )
            assertEquals(emptyMap<String, LiveGrant>(), model.state.value.hidden)
            assertEquals(1, framed.size)
        }

    @Test
    fun `Show frames the dot and its trail once, and a friend who moves never moves the map`() =
        runTest {
            val model = shown()
            val shown = backgroundScope.async { model.show(liveSource(1)) }
            runCurrent()
            assertTrue(shown.await())
            assertEquals(1, released)
            assertEquals(LatLon(61.63, 8.30), framed.single().first())
            assertEquals(4, framed.single().size)

            var version = 1L
            api.list = { liveList(liveWalk(version = ++version, lon = 8.30 + version / 100.0)) }
            api.news = { liveDetail(liveWalk(version = version, lon = 8.30 + version / 100.0)) }
            after(60_000)
            assertTrue(version > 5)
            assertEquals(1, framed.size)
        }

    @Test
    fun `Show does nothing while the map is not free, and a press is called off when it stops being`() =
        runTest {
            val model = shown()
            model.setFree(false)
            assertFalse(model.state.value.canShow)
            val refusedShow = backgroundScope.async { model.show(liveSource(1)) }
            runCurrent()
            assertFalse(refusedShow.await())
            assertEquals(0, released)

            model.setFree(true)
            val gate = CompletableDeferred<Unit>()
            api.listGate = gate
            val called = backgroundScope.async { model.show(liveSource(1)) }
            runCurrent()
            model.setFree(false)
            api.listGate = null
            gate.complete(Unit)
            runCurrent()
            assertFalse(called.await())
            assertEquals(emptyList<Any>(), framed)
        }

    @Test
    fun `a press called off, or one that waits too long, takes the map nowhere`() =
        runTest {
            val model = shown()
            api.listGate = CompletableDeferred()
            val off = backgroundScope.async { model.show(liveSource(1)) }
            runCurrent()
            model.cancelShow()
            runCurrent()
            assertFalse(off.await())

            val slow = backgroundScope.async { model.show(liveSource(1)) }
            runCurrent()
            after(SHOW_WAIT_MS + 1)
            assertFalse(slow.await())
            assertEquals(emptyList<Any>(), framed)
        }

    @Test
    fun `a press on a dot opens its card and draws its trail, and a second press closes it`() =
        runTest {
            api.list = { liveList(liveWalk(1), liveWalk(2)) }
            api.detail = { uuid -> liveDetail(liveWalk(if (uuid == liveUuid(2)) 2 else 1)) }
            val model = shown()
            model.pick(liveSource(2))
            runCurrent()
            assertEquals(
                liveSource(2),
                model.state.value.focused
                    ?.source,
            )
            assertEquals(
                liveSource(2),
                model.state.value.trail
                    ?.walk
                    ?.grant
                    ?.source,
            )
            assertEquals(emptyList<Any>(), framed)
            model.pick(liveSource(2))
            assertNull(model.state.value.focused)
        }

    @Test
    fun `a position is said to be old from forty-five seconds`() =
        runTest {
            api.list = { liveList(liveWalk(age = 40_000)) }
            api.detail = { liveDetail(liveWalk(age = 40_000)) }
            val model = shown()
            assertEquals(emptySet<String>(), model.state.value.stale)
            after(5_000)
            assertEquals(setOf(liveSource(1)), model.state.value.stale)
        }

    @Test
    fun `Hide pressed while a trail is on its way holds`() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            api.detailGate = gate
            val model = shown()
            model.hide(liveSource(1))
            gate.complete(Unit)
            runCurrent()
            assertEquals(emptyList<LiveWalk>(), model.state.value.walks)
            assertNull(model.state.value.trail)
            assertEquals(setOf(liveSource(1)), model.state.value.hidden.keys)
        }

    @Test
    fun `another dot pressed while a trail is on its way is the one that is drawn`() =
        runTest {
            api.list = { liveList(liveWalk(1), liveWalk(2)) }
            api.detail = { uuid -> liveDetail(liveWalk(if (uuid == liveUuid(2)) 2 else 1)) }
            val gate = CompletableDeferred<Unit>()
            api.detailGate = gate
            val model = shown()
            model.pick(liveSource(2))
            api.detailGate = null
            gate.complete(Unit)
            runCurrent()
            assertEquals(
                liveSource(2),
                model.state.value.trail
                    ?.walk
                    ?.grant
                    ?.source,
            )
            assertEquals(
                liveSource(2),
                model.state.value.focused
                    ?.source,
            )
        }

    /** How many times `what` made everything go with no fade, on a model that shows a walk; `what` has to take it off. */
    private fun TestScope.cutBy(what: (LiveFriends) -> Unit): Int {
        api.listGate = null
        api.list = { liveList(liveWalk()) }
        api.detail = { liveDetail() }
        login = Login("tok", account)
        recording = false
        val model = shown()
        assertTrue(
            model.state.value.walks
                .isNotEmpty(),
        )
        val before = model.state.value.cuts
        what(model)
        runCurrent()
        assertEquals("it is taken off", emptyList<LiveWalk>(), model.state.value.walks)
        return model.state.value.cuts - before
    }

    @Test
    fun `out of sight, recording, a 401, another account and a log out take everything with no fade`() =
        runTest {
            assertTrue("out of sight", cutBy { it.use(false) } > 0)
            assertTrue("recording", cutBy { it.setRecording(true) } > 0)
            assertTrue(
                "a walk the recorder has not told of yet",
                cutBy {
                    recording = true
                    after(10_000)
                } > 0,
            )
            assertTrue(
                "a 401 on the list",
                cutBy {
                    api.list = { Reply(401) }
                    after(10_000)
                } > 0,
            )
            assertTrue(
                "a 401 on the trail",
                cutBy {
                    api.list = { liveList(liveWalk(epoch = 2)) }
                    api.detail = { Reply(401) }
                    after(10_000)
                } > 0,
            )
            assertTrue("another account", cutBy { it.setOwner(Owners.account(2)) } > 0)
            assertTrue("a log out and Remove everything", cutBy { it.forget() } > 0)
        }

    @Test
    fun `what is withdrawn is left to fade`() =
        runTest {
            assertEquals("hidden", 0, cutBy { it.hide(liveSource(1)) })
            assertEquals(
                "the lease is over",
                0,
                cutBy {
                    // No later read is answered, so nothing renews it.
                    api.listGate = CompletableDeferred()
                    after(30_000)
                },
            )
            assertEquals(
                "gone from the list",
                0,
                cutBy {
                    api.list = { liveList() }
                    after(10_000)
                },
            )
            assertEquals(
                "a trail answered 404",
                0,
                cutBy {
                    api.list = { liveList(liveWalk(epoch = 2)) }
                    api.detail = { Reply(404) }
                    after(10_000)
                },
            )
            assertEquals(
                "an ended friendship",
                0,
                cutBy {
                    api.list = { liveList() }
                    it.reload()
                },
            )
            assertEquals("offline", 0, cutBy { it.setOnline(false) })
            assertEquals(
                "a failed read",
                0,
                cutBy {
                    api.list = { Reply(503) }
                    after(13_000)
                },
            )
        }

    @Test
    fun `going out of sight while something fades still takes it at once`() =
        runTest {
            val model = shown()
            model.setOnline(false)
            val fading = model.state.value.cuts
            assertEquals(emptyList<LiveWalk>(), model.state.value.walks)
            model.use(false)
            assertTrue(model.state.value.cuts > fading)
        }

    /** Two friends out; the second one's dot has been pressed, so its trail is the one drawn (a first look would take the first). */
    private fun TestScope.secondPicked(): LiveFriends {
        api.list = { liveList(liveWalk(1), liveWalk(2)) }
        api.detail = { uuid -> liveDetail(liveWalk(if (uuid == liveUuid(2)) 2 else 1)) }
        val model = shown()
        model.pick(liveSource(2))
        runCurrent()
        assertEquals(liveSource(2), model.drawn())
        return model
    }

    private fun LiveFriends.drawn() =
        state.value.trail
            ?.walk
            ?.grant
            ?.source

    private fun LiveFriends.onMap() = state.value.walks.map { it.grant.source }

    /** The second friend has moved on, so the next read asks for what changed of its trail, and gets [news]. */
    private fun secondMovesOn(news: Reply) {
        api.list = { liveList(liveWalk(1), liveWalk(2, version = 2)) }
        api.news = { news }
        api.detail = { news }
    }

    private fun secondAnswers() {
        api.detail = { liveDetail(liveWalk(2, version = 2)) }
    }

    @Test
    fun `a trail that was lost stays as it was, with its walk, and is read again after 1 s and 2 s`() =
        runTest {
            val model = secondPicked()
            val before = model.seen()
            secondMovesOn(Reply(500))
            after(10_000)
            assertEquals("the friend moved on, and the trail to there was lost", before, model.seen())

            val asked = lists
            after(999)
            assertEquals(asked, lists)
            after(1)
            assertEquals("after 1 s", asked + 1, lists)
            after(1_999)
            assertEquals(asked + 1, lists)
            assertEquals(before, model.seen())
            api.news = { liveDetail(liveWalk(2, version = 2)) }
            after(1)
            assertEquals("after 2 s more", asked + 2, lists)
            assertEquals(before, model.seen())
            assertEquals(
                2L,
                model.state.value.trail!!
                    .walk.projectionVersion,
            )
        }

    @Test
    fun `a trail that is lost three times takes its walk off and keeps the selection`() =
        runTest {
            val model = secondPicked()
            secondMovesOn(Reply(500))
            after(12_999)
            assertEquals(listOf(liveSource(1), liveSource(2)), model.onMap())
            after(1)
            assertEquals(listOf(liveSource(1)), model.onMap())
            assertNull(model.drawn())
            assertTrue(model.state.value.failed)

            secondAnswers()
            after(10_000)
            assertEquals(liveSource(2), model.drawn())
            assertEquals(liveSource(2), model.card)
            assertFalse(model.state.value.failed)
        }

    @Test
    fun `a first look whose trail is lost keeps the dot that the list allows`() =
        runTest {
            api.detail = { Reply(0) }
            val model = shown()
            assertEquals(listOf(listOf(liveSource(1)), null, null, false), model.seen())
            api.detail = { liveDetail() }
            after(1_000)
            assertEquals(liveSource(1), model.drawn())
        }

    private val LiveFriends.card get() =
        state.value.focusedWalk
            ?.grant
            ?.source

    @Test
    fun `an open card waits while its walk's trail cannot be read, and comes back with it`() =
        runTest {
            val model = secondPicked()
            assertEquals(liveSource(2), model.card)
            secondMovesOn(Reply(429, retryAfterS = 45))
            after(10_000)
            assertNull("no card for a walk that is off", model.card)
            assertEquals(
                liveSource(2),
                model.state.value.focused
                    ?.source,
            )

            // The other walk's lease runs out meanwhile.
            after(44_000)
            assertEquals(emptyList<String>(), model.onMap())
            secondAnswers()
            after(1_000)
            assertEquals(liveSource(2), model.card)
        }

    @Test
    fun `a card closed while its walk is off stays closed, and one whose walk leaves the list is closed`() =
        runTest {
            val model = secondPicked()
            secondMovesOn(Reply(503))
            after(13_000)
            assertEquals(listOf(liveSource(1)), model.onMap())
            model.dismiss()
            secondAnswers()
            after(10_000)
            assertEquals(liveSource(2), model.drawn())
            assertNull(model.card)

            model.pick(liveSource(2))
            secondMovesOn(Reply(503))
            api.list = { liveList(liveWalk(1), liveWalk(2, version = 3)) }
            after(13_000)
            assertEquals(listOf(liveSource(1)), model.onMap())
            api.list = { liveList(liveWalk(1)) }
            after(10_000)
            assertNull(model.state.value.focused)
        }

    @Test
    fun `a trail answer too big or garbled to read is no reason to forget the selection`() =
        runTest {
            val model = secondPicked()
            // What ApiCaller makes of an answer over its bound, or of one that is no JSON.
            secondMovesOn(Reply(200))
            after(10_000)
            assertEquals(listOf(liveSource(1)), model.onMap())
            assertTrue(model.state.value.failed)

            val asked = lists
            secondAnswers()
            after(9_999)
            assertEquals("no hurry: the same answer would come back, as on the web", asked, lists)
            after(1)
            assertEquals(liveSource(2), model.drawn())
            assertFalse(model.state.value.failed)
        }

    @Test
    fun `a 429 on a trail holds the reads back and keeps the selection`() =
        runTest {
            val model = secondPicked()
            secondMovesOn(Reply(429, retryAfterS = 45))
            after(10_000)
            assertEquals(listOf(liveSource(1)), model.onMap())
            assertTrue(model.state.value.failed)

            val asked = api.calls.size
            secondAnswers()
            model.retry()
            after(44_000)
            assertEquals(asked, api.calls.size)
            after(1_000)
            assertEquals(liveSource(2), model.drawn())
            assertFalse(model.state.value.failed)
        }

    @Test
    fun `a Show whose trail cannot be read takes the map nowhere and says the read failed`() =
        runTest {
            api.detail = { Reply(503) }
            val model = shown()
            val shown = backgroundScope.async { model.show(liveSource(1)) }
            after(3_000)
            assertFalse(shown.await())
            assertEquals(emptyList<Any>(), framed)
            assertEquals(emptyList<String>(), model.onMap())
            assertTrue(model.state.value.failed)
        }

    @Test
    fun `a walk that is not to be shown goes, its selection with it, and nothing is called failed`() =
        runTest {
            listOf(
                "403" to Reply(403),
                "another consent" to liveDetail(liveWalk(2, epoch = 3, version = 2)),
                "a consent that is over" to liveDetail(liveWalk(2, version = 2, lease = 0)),
            ).forEach { (what, answer) ->
                login = Login("tok", account)
                val model = secondPicked()
                // A press is for the consent it was made on, so a later one is another consent.
                secondMovesOn(answer)
                val pressed = backgroundScope.async { model.show(liveSource(2)) }
                runCurrent()
                assertFalse(what, pressed.await())
                assertEquals(what, listOf(liveSource(1)), model.onMap())
                assertFalse(what, model.state.value.failed)
                val asked = lists
                after(9_999)
                assertEquals(what, asked, lists)
                model.use(false)
                api.news = { Reply(0) }
            }
        }

    @Test
    fun `with the minute used up the trail that is held stays until its own lease ends`() =
        runTest {
            var version = 1L
            api.list = { liveList(liveWalk(version = version)) }
            api.detail = { liveDetail(liveWalk(version = version)) }
            api.news = { liveDetail(liveWalk(version = version)) }
            val model = shown()
            repeat(23) {
                version++
                model.retry()
                runCurrent()
            }
            model.retry()
            runCurrent()
            assertEquals(49, api.calls.size)
            version++
            after(10_000)
            assertEquals("the list, and no room for the trail", 50, api.calls.size)
            assertEquals(liveSource(1), model.drawn())
            assertEquals(listOf(liveSource(1)), model.onMap())
            assertFalse(model.state.value.failed)
            after(19_999)
            assertEquals(liveSource(1), model.drawn())
            after(1)
            assertNull("30 s after it was read", model.drawn())
            assertEquals("the walk was listed later and is still within its lease", listOf(liveSource(1)), model.onMap())
        }

    @Test
    fun `after a lost answer or a 5xx the list is asked again after 1 s and 2 s, then at its own pace`() =
        runTest {
            shown()

            fun TestScope.nextAfter(ms: Long) {
                val asked = lists
                after(ms - 1)
                assertEquals("not before $ms ms", asked, lists)
                after(1)
                assertEquals("at $ms ms", asked + 1, lists)
            }
            api.list = { Reply(0) }
            nextAfter(10_000)
            nextAfter(1_000)
            api.list = { Reply(503) }
            nextAfter(2_000)
            nextAfter(10_000)
            api.list = { liveList(liveWalk()) }
            nextAfter(10_000)
            api.list = { Reply(500) }
            nextAfter(10_000)
            // An answer came between, so the count starts over.
            nextAfter(1_000)
            api.list = { Reply(404) }
            nextAfter(2_000)
            nextAfter(10_000)
        }

    @Test
    fun `an answer that goes back to an older consent or version is refused`() =
        runTest {
            val newest = { liveList(liveWalk(epoch = 2, version = 5)) }
            api.list = newest
            api.detail = { liveDetail(liveWalk(epoch = 2, version = 5)) }
            val model = shown()
            listOf("consent" to liveWalk(epoch = 1, version = 9), "version" to liveWalk(epoch = 2, version = 4)).forEach { (what, older) ->
                api.list = newest
                after(10_000)
                assertEquals(what, listOf(liveSource(1)), model.onMap())
                api.list = { liveList(older) }
                after(10_000)
                assertEquals(what, emptyList<String>(), model.onMap())
                assertTrue(what, model.state.value.failed)
            }
        }

    @Test
    fun `a selection goes on into a consent that moved between the list and the trail, a first look and a press do not`() =
        runTest {
            api.detail = { liveDetail(liveWalk(epoch = 2)) }
            val model = shown()
            assertEquals("a first look", emptyList<String>(), model.onMap())
            val pressed = backgroundScope.async { model.show(liveSource(1)) }
            after(10_000)
            assertFalse(pressed.await())
            assertEquals("a press", emptyList<Any>(), framed)

            api.detail = { liveDetail() }
            after(10_000)
            assertEquals(liveSource(1), model.drawn())
            api.list = { liveList(liveWalk(version = 2)) }
            api.news = { liveDetail(liveWalk(epoch = 2, version = 2)) }
            after(10_000)
            assertEquals(liveSource(1), model.drawn())
            assertEquals(
                2L,
                model.state.value.trail!!
                    .walk.grant.epoch,
            )
        }

    /** Stands for the thread a trail's answer is read on: nothing of it is done until [run]. */
    private class Parsing : CoroutineDispatcher() {
        private val waiting = ArrayDeque<Runnable>()
        val size get() = waiting.size

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            waiting.add(block)
        }

        fun run() {
            while (waiting.isNotEmpty()) waiting.removeFirst().run()
        }
    }

    @Test
    fun `a trail that is still being read when everything goes is never put back`() =
        runTest {
            listOf<Pair<String, (LiveFriends) -> Unit>>(
                "out of sight" to { it.use(false) },
                "another account" to { it.setOwner(Owners.account(2)) },
                "a log out" to { it.forget() },
                "offline" to { it.setOnline(false) },
            ).forEach { (what, gone) ->
                val parsing = Parsing()
                val model = model(parsing)
                model.setOwner(account)
                model.use(true)
                runCurrent()
                assertEquals("$what: the answer is read off the model's own thread", 1, parsing.size)
                assertEquals("$what: the dot does not wait for it", listOf(liveSource(1)), model.onMap())
                gone(model)
                parsing.run()
                runCurrent()
                assertNull(what, model.state.value.trail)
                assertEquals(what, emptyList<String>(), model.onMap())
                model.use(false)
                runCurrent()
            }
        }

    @Test
    fun `a trail read off the model's thread is shown once it is read`() =
        runTest {
            val parsing = Parsing()
            val model = model(parsing)
            model.setOwner(account)
            model.use(true)
            runCurrent()
            assertNull(model.state.value.trail)
            parsing.run()
            runCurrent()
            assertEquals(liveSource(1), model.drawn())
            model.use(false)
        }

    @Test
    fun `what is held never prints a name or a place`() =
        runTest {
            val model = shown()
            val walk =
                model.state.value.walks
                    .single()
            val printed = listOf(walk, walk.position, model.state.value.trail).joinToString()
            listOf("Kari", "8.3", "61.6").forEach { assertFalse(printed, printed.contains(it)) }
        }
}
