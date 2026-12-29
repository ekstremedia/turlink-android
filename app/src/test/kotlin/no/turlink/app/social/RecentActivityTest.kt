package no.turlink.app.social

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners
import no.turlink.app.sync.Login
import no.turlink.app.sync.Reply
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Recent activity (`GET activity`, `POST activity/{id}/read`; `docs/map-screen.md`, "As built on Android (recent activity)"; D73),
 * driven with a fake server and made-up people.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecentActivityTest {
    private val api = FakeSocialApi()
    private val account = Owners.account(1)
    private var login: Login? = Login("tok-a1", account)
    private val refusals = mutableListOf<Pair<Owner, Boolean>>()

    private fun TestScope.model() =
        RecentActivity(
            kotlinx.coroutines.CoroutineScope(StandardTestDispatcher(testScheduler)),
            object : ActivityDeps {
                override val api = this@RecentActivityTest.api

                override suspend fun login() = this@RecentActivityTest.login

                override fun refused(
                    owner: Owner,
                    accountDeleted: Boolean,
                ) {
                    refusals += owner to accountDeleted
                }
            },
        )

    /** A signed-in person's friends screen is in front, and what [api] lists has been read. */
    private fun TestScope.shown(): RecentActivity {
        val model = model()
        model.setOwner(account)
        model.use(true)
        advanceUntilIdle()
        return model
    }

    private val RecentActivity.ids get() = state.value.items.map { it.id }

    private fun page(
        ids: LongProgression,
        next: Long? = null,
        read: Boolean = false,
    ) = Reply(200, Wire.activityBody(*ids.map { Wire.activityItem(it, read = read) }.toTypedArray(), next = next))

    /** Twenty entries a page, newest first, of [pages] pages: page 1 holds the highest numbers. */
    private fun pages(pages: Int) {
        api.activityReply = { before ->
            val top = (before ?: (pages * 20L + 1)) - 1
            val bottom = top - 19
            page(top downTo bottom, next = bottom.takeIf { it > 1 })
        }
    }

    // ----------------------------------------------------------------------------------------------------------------
    // When it asks

    @Test
    fun `it reads when the friends screen comes to the front, and never on a timer`() =
        runTest {
            api.activityReply = { page(3L downTo 1L) }
            val model = shown()
            assertEquals(listOf(3L, 2L, 1L), model.ids)
            advanceTimeBy(3_600_000)
            advanceUntilIdle()
            assertEquals(listOf("activity"), api.calls)
            model.use(false)
            advanceUntilIdle()
            assertEquals("leaving asks nothing", listOf("activity"), api.calls)
            model.use(true)
            advanceUntilIdle()
            assertEquals("and coming back reads again", listOf("activity", "activity"), api.calls)
            assertEquals("reading marks nothing", 0, api.calls.count { it.startsWith("read") })
        }

    @Test
    fun `a guest and a screen that is not in front ask nothing`() =
        runTest {
            val model = model()
            model.use(true)
            advanceUntilIdle()
            model.reload()
            model.more()
            model.mark(1)
            advanceUntilIdle()
            model.use(false)
            model.setOwner(account)
            model.reload()
            model.fresh()
            model.retry()
            advanceUntilIdle()
            assertEquals(emptyList<String>(), api.calls)
        }

    @Test
    fun `a login of another owner than the one told of is not used, and no login asks nothing`() =
        runTest {
            login = Login("tok-b", Owners.account(2))
            val model = shown()
            assertEquals(emptyList<String>(), api.calls)
            login = null
            model.reload()
            advanceUntilIdle()
            assertEquals(emptyList<String>(), api.calls)
            login = Login("tok-a1", account)
            model.reload()
            advanceUntilIdle()
            assertEquals("the owner's own login does ask", listOf("activity"), api.calls)
        }

    // ----------------------------------------------------------------------------------------------------------------
    // Leaving the screen

    @Test
    fun `leaving drops what was listed at once, and coming back reads as far as before`() =
        runTest {
            pages(3)
            val model = shown()
            model.more()
            advanceUntilIdle()
            val cuts = model.state.value.cuts
            model.use(false)
            // At once: a login refused while the app is away must leave no names to draw on the way back.
            assertEquals(ActivityState(cuts = cuts + 1), model.state.value)
            api.calls.clear()
            model.use(true)
            advanceUntilIdle()
            assertEquals("as deep as before", listOf("activity", "activity 41"), api.calls)
            assertEquals(40, model.ids.size)
            assertNull("what was said before is not said again", model.state.value.announced)
        }

    @Test
    fun `a mark that fails after the screen was left says nothing, and its 401 is still passed on`() =
        runTest {
            listOf(500, 401).forEach { status ->
                login = Login("tok-$status", account)
                api.activityReply = { page(2L downTo 1L) }
                val model = shown()
                val held = CompletableDeferred<Unit>()
                api.holdRead = held
                api.readReply = { Reply(status) }
                model.mark(2)
                advanceUntilIdle()
                api.holdRead = null
                model.use(false)
                val left = model.state.value
                refusals.clear()
                held.complete(Unit)
                advanceUntilIdle()
                assertEquals("$status", ActivityState(cuts = if (status == 401) left.cuts + 1 else left.cuts), model.state.value)
                assertEquals("$status", if (status == 401) listOf(account to false) else emptyList(), refusals)
            }
        }

    // ----------------------------------------------------------------------------------------------------------------
    // The network coming back while a request is out

    /** A read, a read of older ones and a mark that are out while the network goes and comes back, and then answer [status]. */
    private fun TestScope.outWhileTheNetworkReturns(
        status: Int,
        press: RecentActivity.() -> Unit,
    ): RecentActivity {
        pages(3)
        api.readReply = { Reply(204) }
        val model = shown()
        if (status != 200) {
            api.activityReply = { Reply(status) }
            api.readReply = { Reply(status) }
        }
        val held = CompletableDeferred<Unit>()
        api.holdActivity = held
        api.holdRead = held
        model.press()
        advanceUntilIdle()
        api.holdActivity = null
        api.holdRead = null
        model.setOnline(false)
        model.setOnline(true)
        api.calls.clear()
        held.complete(Unit)
        return model
    }

    private val presses = listOf<RecentActivity.() -> Unit>({ reload() }, { more() }, { mark(60) })

    @Test
    fun `what failed while the network returned is read once more`() =
        runTest {
            presses.forEach { press ->
                val model = outWhileTheNetworkReturns(0, press)
                pages(3)
                advanceUntilIdle()
                assertEquals(listOf("activity"), api.calls)
                assertEquals(20, model.ids.size)
                assertEquals(false, model.state.value.failed)
            }
        }

    @Test
    fun `it is read only once more, and not after a request that went through`() =
        runTest {
            presses.forEach { press ->
                val failing = outWhileTheNetworkReturns(0, press)
                advanceUntilIdle()
                assertEquals(listOf("activity"), api.calls)
                assertTrue(failing.state.value.failed)

                val fine = outWhileTheNetworkReturns(200, press)
                advanceUntilIdle()
                assertEquals(emptyList<String>(), api.calls)
                api.activityReply = { Reply(500) }
                fine.reload()
                advanceUntilIdle()
                assertEquals("and the return is forgotten", listOf("activity"), api.calls)
            }
        }

    // ----------------------------------------------------------------------------------------------------------------
    // The answer

    @Test
    fun `an entry is bounded, a kind that is not known is skipped, and so is one that cannot be read`() =
        runTest {
            api.activityReply = {
                Reply(
                    200,
                    Wire.activityBody(
                        Wire.activityItem(9, "request", name = "Ola\u202E\u0007 " + "x".repeat(300)),
                        Wire.activityItem(8, "accepted", name = "", username = "u".repeat(300)),
                        Wire.activityItem(7, "wave"),
                        Wire.activityItem(6, "share"),
                        Wire.activityItem(5).put("id", "5"),
                        Wire.activityItem(4).put("read", "no"),
                        Wire.activityItem(3).put("username", "\u202E"),
                    ),
                )
            }
            val items = shown().state.value.items
            assertEquals(listOf(9L, 8L, 6L), items.map { it.id })
            assertEquals(listOf(ActivityKind.REQUEST, ActivityKind.ACCEPTED, ActivityKind.SHARE), items.map { it.kind })
            assertEquals("Ola " + "x".repeat(MAX_NAME - 4), items[0].name)
            assertEquals("no name: the username", "u".repeat(MAX_NAME), items[1].name)
            assertTrue("a printed item says nothing of anyone", "Ola" !in items.toString())
        }

    @Test
    fun `an answer that is not the contract's is no answer`() {
        val item = Wire.activityItem(1)
        val bad =
            listOf(
                Reply(0),
                Reply(500),
                Reply(429),
                Reply(200),
                Reply(200, JSONObject().put("items", "none")),
                Reply(200, Wire.activityBody(*Array(ActivityJson.PAGE + 1) { Wire.activityItem(it + 1L) })),
                Reply(200, JSONObject().put("items", JSONArray().put(item)).put("next", "older")),
                Reply(200, JSONObject().put("items", JSONArray().put(item)).put("next", -1)),
            )
        bad.forEach { assertNull(it.toString(), ActivityJson.page(it)) }
        assertEquals(20, ActivityJson.page(page(20L downTo 1L))?.items?.size)
        assertNull(ActivityJson.page(Reply(200, JSONObject().put("items", JSONArray())))?.next)
    }

    @Test
    fun `a read that fails takes the list away, and Try again reads it`() =
        runTest {
            api.activityReply = { page(2L downTo 1L) }
            val model = shown()
            api.activityReply = { Reply(500) }
            model.reload()
            advanceUntilIdle()
            assertEquals(emptyList<Long>(), model.ids)
            assertTrue(model.state.value.failed)
            assertNull(model.state.value.announced)
            api.activityReply = { page(2L downTo 1L) }
            model.retry()
            advanceUntilIdle()
            assertEquals(listOf(2L, 1L), model.ids)
            assertEquals(false, model.state.value.failed)
        }

    @Test
    fun `the network coming back reads again after a failure, and only then`() =
        runTest {
            api.activityReply = { Reply(0) }
            val model = shown()
            model.setOnline(false)
            api.activityReply = { page(1L downTo 1L) }
            model.setOnline(true)
            advanceUntilIdle()
            assertEquals(listOf(1L), model.ids)
            api.calls.clear()
            model.setOnline(false)
            model.setOnline(true)
            advanceUntilIdle()
            assertEquals(emptyList<String>(), api.calls)
        }

    // ----------------------------------------------------------------------------------------------------------------
    // Mark as read

    @Test
    fun `mark as read marks the one entry, and a second press meanwhile is not sent`() =
        runTest {
            api.activityReply = { page(2L downTo 1L) }
            val model = shown()
            api.holdRead = CompletableDeferred()
            model.mark(2)
            advanceUntilIdle()
            model.mark(1)
            model.mark(2)
            api.holdRead?.complete(Unit)
            advanceUntilIdle()
            assertEquals(listOf("activity", "read 2"), api.calls)
            assertEquals(
                listOf(true, false),
                model.state.value.items
                    .map { it.read },
            )
            model.mark(2)
            model.mark(77)
            advanceUntilIdle()
            assertEquals("read or unknown: nothing to send", listOf("activity", "read 2"), api.calls)
        }

    @Test
    fun `an entry that is gone reads the list again`() =
        runTest {
            api.activityReply = { page(2L downTo 1L) }
            val model = shown()
            api.readReply = { Reply(404) }
            api.activityReply = { page(1L downTo 1L) }
            model.mark(2)
            advanceUntilIdle()
            assertEquals(listOf("activity", "read 2", "activity"), api.calls)
            assertEquals(listOf(1L), model.ids)
            assertEquals(false, model.state.value.failed)
        }

    @Test
    fun `a mark that does not go takes the list away`() =
        runTest {
            listOf(0, 429, 503).forEach { status ->
                api.activityReply = { page(2L downTo 1L) }
                val model = shown()
                api.readReply = { Reply(status) }
                model.mark(2)
                advanceUntilIdle()
                assertEquals(emptyList<Long>(), model.ids)
                assertTrue(model.state.value.failed)
                model.forget()
            }
        }

    @Test
    fun `a read asked for while a mark is out follows it`() =
        runTest {
            api.activityReply = { page(2L downTo 1L) }
            val model = shown()
            api.holdRead = CompletableDeferred()
            model.mark(2)
            advanceUntilIdle()
            model.reload()
            advanceUntilIdle()
            assertEquals(listOf("activity", "read 2"), api.calls)
            api.activityReply = { page(3L downTo 1L) }
            api.holdRead?.complete(Unit)
            advanceUntilIdle()
            assertEquals(listOf("activity", "read 2", "activity"), api.calls)
            assertEquals(listOf(3L, 2L, 1L), model.ids)
        }

    // ----------------------------------------------------------------------------------------------------------------
    // Older entries

    @Test
    fun `older entries are asked for with the answer's next, up to two hundred`() =
        runTest {
            pages(12)
            val model = shown()
            assertEquals(20, model.ids.size)
            repeat(ACTIVITY_MAX_PAGES - 1) {
                model.more()
                // A second press while the first is out is not sent.
                model.more()
                advanceUntilIdle()
            }
            assertEquals(ACTIVITY_MAX_PAGES * 20, model.ids.size)
            assertEquals(ACTIVITY_MAX_PAGES, api.calls.size)
            assertEquals("activity 221", api.calls[1])
            assertNull("no more are offered", model.state.value.older)
            model.more()
            advanceUntilIdle()
            assertEquals(ACTIVITY_MAX_PAGES, api.calls.size)
        }

    @Test
    fun `a read again goes back over the pages listed, at most four`() =
        runTest {
            pages(8)
            val model = shown()
            model.more()
            advanceUntilIdle()
            api.calls.clear()
            model.reload()
            advanceUntilIdle()
            assertEquals(listOf("activity", "activity 141"), api.calls)
            assertEquals(40, model.ids.size)
            repeat(4) {
                model.more()
                advanceUntilIdle()
            }
            assertEquals(120, model.ids.size)
            api.calls.clear()
            model.reload()
            advanceUntilIdle()
            assertEquals(ACTIVITY_REREAD_PAGES, api.calls.size)
            assertEquals(80, model.ids.size)
            assertEquals(81L, model.state.value.older)
        }

    @Test
    fun `older entries that cannot be read take the list away, and Try again starts from the newest`() =
        runTest {
            pages(3)
            val model = shown()
            api.activityReply = { Reply(500) }
            model.more()
            advanceUntilIdle()
            assertTrue(model.state.value.failed)
            assertEquals(emptyList<Long>(), model.ids)
            pages(3)
            api.calls.clear()
            model.retry()
            advanceUntilIdle()
            assertEquals(listOf("activity"), api.calls)
        }

    // ----------------------------------------------------------------------------------------------------------------
    // What drops it all

    /**
     * A read, a read of older ones and a mark of the first account, each still on its way when [drop] happens and the next account,
     * signed in already, has its own list up: whether the old answer comes as a success, a failure or a `401`, it changes nothing.
     */
    private fun TestScope.lateAnswers(drop: RecentActivity.() -> Unit) {
        val other = Owners.account(2)
        presses.forEachIndexed { n, press ->
            listOf(200, 500, 401).forEach { late ->
                pages(3)
                login = Login("tok-a$n$late", account)
                api.readReply = { Reply(if (late == 200) 204 else late) }
                val model = shown()
                if (late != 200) api.activityReply = { Reply(late) }
                val held = CompletableDeferred<Unit>()
                api.holdActivity = held
                api.holdRead = held
                model.press()
                advanceUntilIdle()
                api.holdActivity = null
                api.holdRead = null
                // The next account's entry has the number of the one that was being marked, and only its own.
                api.activityReply = { page(60L downTo 59L) }
                login = Login("tok-b$n$late", other)
                model.drop()
                model.setOwner(other)
                model.reload()
                advanceUntilIdle()
                val listed = model.state.value
                refusals.clear()
                held.complete(Unit)
                advanceUntilIdle()
                assertEquals("press $n, answer $late", listed, model.state.value)
                assertEquals(listOf(60L, 59L), model.ids)
                assertEquals(emptyList<Pair<Owner, Boolean>>(), refusals)
            }
        }
    }

    @Test
    fun `forgetting drops it all, and no late answer brings it back`() = runTest { lateAnswers { forget() } }

    @Test
    fun `another account drops it all, and no late answer brings it back`() = runTest { lateAnswers { setOwner(Owners.account(2)) } }

    @Test
    fun `a log out drops it all, and no late answer brings it back`() = runTest { lateAnswers { setOwner(Owners.GUEST) } }

    @Test
    fun `an answer for a login that is over is nobody's, before the model is told`() =
        runTest {
            api.activityReply = { page(2L downTo 1L) }
            api.holdActivity = CompletableDeferred()
            val model = shown()
            login = Login("tok-b", Owners.account(2))
            api.holdActivity?.complete(Unit)
            advanceUntilIdle()
            assertEquals(emptyList<Long>(), model.ids)
        }

    @Test
    fun `an older read that answers late does not overwrite a later one`() =
        runTest {
            val held = CompletableDeferred<Unit>()
            api.activityReply = { page(9L downTo 9L) }
            api.holdActivity = held
            val model = shown()
            api.holdActivity = null
            api.activityReply = { page(2L downTo 1L) }
            model.reload()
            advanceUntilIdle()
            held.complete(Unit)
            advanceUntilIdle()
            assertEquals(listOf(2L, 1L), model.ids)
        }

    @Test
    fun `an answer that comes after the screen was left is dropped`() =
        runTest {
            api.activityReply = { page(2L downTo 1L) }
            api.holdActivity = CompletableDeferred()
            val model = shown()
            model.use(false)
            api.holdActivity?.complete(Unit)
            advanceUntilIdle()
            assertEquals(emptyList<Long>(), model.ids)
        }

    @Test
    fun `a 401 of a read, of older ones and of a mark drops it all and is told where every 401 is`() =
        runTest {
            val presses =
                listOf<RecentActivity.() -> Unit>(
                    { reload() },
                    { more() },
                    { mark(60) },
                )
            presses.forEachIndexed { n, press ->
                pages(3)
                login = Login("tok-$n", account)
                api.readReply = { Reply(204) }
                val model = shown()
                val before = model.state.value.cuts
                val deleted = n == 2
                val body = JSONObject().put("message", if (deleted) "api.error.account_deleted" else "api.error.unauthenticated")
                api.activityReply = { Reply(401, body) }
                api.readReply = { Reply(401, body) }
                refusals.clear()
                model.press()
                advanceUntilIdle()
                assertEquals(ActivityState(cuts = before + 1), model.state.value)
                assertEquals(listOf(account to deleted), refusals)
                api.calls.clear()
                model.reload()
                model.retry()
                advanceUntilIdle()
                assertEquals("the refused token asks no more", emptyList<String>(), api.calls)
            }
        }

    @Test
    fun `a late 401 of a login that is over says nothing about the new one`() =
        runTest {
            api.activityReply = { Reply(401) }
            api.holdActivity = CompletableDeferred()
            shown()
            login = Login("tok-a2", account)
            api.holdActivity?.complete(Unit)
            advanceUntilIdle()
            assertEquals(emptyList<Pair<Owner, Boolean>>(), refusals)
        }

    @Test
    fun `the screen opened anew starts with nothing listed and reads again`() =
        runTest {
            pages(3)
            val model = shown()
            model.more()
            advanceUntilIdle()
            api.holdActivity = CompletableDeferred()
            api.calls.clear()
            model.fresh()
            assertEquals(emptyList<Long>(), model.ids)
            api.holdActivity?.complete(Unit)
            advanceUntilIdle()
            assertEquals("one page again", listOf("activity"), api.calls)
            assertEquals(20, model.ids.size)
        }

    @Test
    fun `older entries still on their way are not added to the screen opened anew`() =
        runTest {
            pages(3)
            val model = shown()
            val held = CompletableDeferred<Unit>()
            api.holdActivity = held
            model.more()
            advanceUntilIdle()
            api.holdActivity = null
            model.fresh()
            advanceUntilIdle()
            held.complete(Unit)
            advanceUntilIdle()
            assertEquals(20, model.ids.size)
        }

    @Test
    fun `a failure that answers after everything was dropped says nothing`() =
        runTest {
            api.activityReply = { Reply(500) }
            val held = CompletableDeferred<Unit>()
            api.holdActivity = held
            val model = shown()
            model.forget()
            held.complete(Unit)
            advanceUntilIdle()
            assertEquals(false, model.state.value.failed)
        }

    // ----------------------------------------------------------------------------------------------------------------
    // What a screen reader is told (the web's rule)

    @Test
    fun `an unread entry is said once, and several as one with their count`() =
        runTest {
            api.activityReply = { page(2L downTo 1L) }
            val model = shown()
            assertEquals(
                2L,
                model.state.value.announced
                    ?.item
                    ?.id,
            )
            assertEquals(
                2,
                model.state.value.announced
                    ?.count,
            )
            model.reload()
            advanceUntilIdle()
            assertEquals(
                "still the same news, not counted again",
                2,
                model.state.value.announced
                    ?.count,
            )
            model.fresh()
            advanceUntilIdle()
            assertNull("said before, on this screen or an earlier visit", model.state.value.announced)
        }

    @Test
    fun `one that committed late is said, an older one that a removal brought onto the page is not`() =
        runTest {
            val of = { ids: List<Long> -> Wire.activityBody(*ids.map { Wire.activityItem(it) }.toTypedArray(), next = 5) }
            api.activityReply = { Reply(200, of(listOf(9, 8, 6, 5))) }
            val model = shown()
            // Seven's row committed after nine's was listed; four is older history that a removal brought onto the page.
            api.activityReply = { Reply(200, of(listOf(9, 8, 7, 6, 4))) }
            model.reload()
            advanceUntilIdle()
            assertEquals(
                7L,
                model.state.value.announced
                    ?.item
                    ?.id,
            )
            assertEquals(
                1,
                model.state.value.announced
                    ?.count,
            )
            api.activityReply = { page(13L downTo 13L, read = true) }
            model.reload()
            advanceUntilIdle()
            assertNull("a read one is not news, and the one that was is gone", model.state.value.announced)
        }

    @Test
    fun `what was marked is no longer said, and another account hears its own`() =
        runTest {
            api.activityReply = { page(1L downTo 1L) }
            val model = shown()
            model.mark(1)
            advanceUntilIdle()
            assertNull(model.state.value.announced)
            model.setOwner(Owners.account(2))
            login = Login("tok-b", Owners.account(2))
            model.reload()
            advanceUntilIdle()
            assertEquals(
                1L,
                model.state.value.announced
                    ?.item
                    ?.id,
            )
        }
}
