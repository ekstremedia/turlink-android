package no.turlink.app.favourites

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners
import no.turlink.app.routes.RoutePreview
import no.turlink.app.routes.RoutesJson
import no.turlink.app.routes.previewBody
import no.turlink.app.routes.refusal
import no.turlink.app.routes.routeBody
import no.turlink.app.routes.walkerNotice
import no.turlink.app.routes.walkerPreviewBody
import no.turlink.app.sync.Login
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
import kotlin.coroutines.CoroutineContext

/** The favourite marked routes (`docs/map-screen.md` R51 and R10a, `docs/app-api.md` "Favourite routes"). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FavouritesTest {
    private val api = FakeFavouritesApi()
    private val store = MemoryGuestFavourites()

    /** What happens while the model reads the phone's list, after the text is got. */
    private var duringRead: () -> Unit = {}
    private val mari = Owners.account(1)
    private val other = Owners.account(2)
    private var login: Login? = null

    /** How often the stored login was read. */
    private var loginReads = 0

    /** How often the store was asked for, which in the app makes its graph where there is none. */
    private var storeAsked = 0
    private var walking: Boolean? = false
    private val refusals = mutableListOf<Pair<Owner, Boolean>>()
    private var time = 1_000L

    private val deps =
        object : FavouritesDeps {
            override val api = this@FavouritesTest.api
            private val phone =
                object : GuestFavouritesStore {
                    override fun read() = this@FavouritesTest.store.read().also { duringRead() }

                    override fun write(text: String) = this@FavouritesTest.store.write(text)
                }
            override val store: GuestFavouritesStore
                get() = phone.also { storeAsked++ }

            override suspend fun login() = this@FavouritesTest.login.also { loginReads++ }

            override suspend fun recording() = walking

            override fun refused(
                owner: Owner,
                accountDeleted: Boolean,
            ) {
                refusals += owner to accountDeleted
            }

            override fun now() = time++
        }

    private fun TestScope.model() = Favourites(deps, backgroundScope)

    private fun Favourites.signIn(owner: Owner) {
        login = if (owner == Owners.GUEST) null else Login(if (owner == mari) "mari" else "other", owner)
        setOwner(owner)
    }

    private fun preview(
        id: String,
        change: JSONObject.() -> Unit = {},
    ): RoutePreview = RoutesJson.preview(previewBody(routeBody(id, change)))!!

    private fun Favourites.ids() =
        state.value.list
            ?.map { it.id }

    private fun Favourites.has(id: String) = state.value.has(preview(id).summary)

    private fun kept() = FavouritesJson.read(store.read()).map { it.id }

    private fun outing(
        id: String,
        route: String,
        covers: Boolean,
    ): JSONObject.() -> Unit =
        {
            put("kind", "outing")
            put("route_id", route)
            put("covers_route", covers)
        }

    // ---- A guest

    @Test
    fun `a guest's favourites are kept on the phone, the newest first, and nothing is sent`() =
        runTest {
            val model = model()
            model.signIn(Owners.GUEST)
            assertNull(model.ids())
            model.load()
            assertEquals(emptyList<String>(), model.ids())
            assertNull(model.set(preview("a"), true))
            assertNull(model.set(preview("b"), true))
            // Saved already: not twice.
            assertNull(model.set(preview("a"), true))
            assertEquals(listOf("b", "a"), model.ids())
            assertEquals(
                "© Kartverket",
                model.state.value.notice
                    ?.attribution,
            )

            // Another start of the app reads the same, with what a row shows.
            val again = model()
            again.signIn(Owners.GUEST)
            again.load()
            assertEquals(model.state.value.list, again.state.value.list)
            val row =
                again.state.value.list!!
                    .first()
            assertEquals("Rute b", row.opens?.name)
            // The preview's line, drawn small in the square of 240.
            assertEquals(1, row.drawing.size)
            assertTrue(row.drawing.single().all { it in 0.0..240.0 })

            assertNull(again.set(preview("b"), false))
            assertEquals(listOf("a"), kept())
            assertTrue(api.calls.isEmpty())
        }

    @Test
    fun `a guest keeps at most 500, and a list that has more is not cut`() =
        runTest {
            val rows = (1..MOST_FAVOURITES).map { Favourite("r$it", 1, preview("r$it").summary) }
            store.write(FavouritesJson.write(rows))
            val model = model()
            model.signIn(Owners.GUEST)
            assertEquals(FavouriteTrouble.FULL, model.set(preview("one-more"), true))
            assertEquals(MOST_FAVOURITES, model.ids()?.size)
            assertEquals(MOST_FAVOURITES, kept().size)
        }

    @Test
    fun `a guest's favourite that the catalogue has lost keeps its name and can only be removed`() =
        runTest {
            val model = model()
            model.signIn(Owners.GUEST)
            model.set(preview("a") { put("number", "12") }, true)
            assertNull(model.lost("a"))
            val lost =
                model.state.value.list!!
                    .single()
            assertTrue(lost.gone)
            assertNull(lost.opens)
            assertEquals("Rute a", lost.name)
            assertEquals("12", lost.number)
            assertEquals(lost, FavouritesJson.read(store.read()).single())

            // A later preview brings it back.
            model.renew(preview("a"))
            assertFalse(
                model.state.value.list!!
                    .single()
                    .gone,
            )

            model.lost("a")
            assertNull(model.remove("a"))
            assertEquals(emptyList<String>(), kept())
        }

    @Test
    fun `an outing that has lapsed gives way to the route its favourite is kept under`() =
        runTest {
            val model = model()
            model.signIn(Owners.GUEST)
            model.set(preview("outing", outing("outing", "route", covers = true)), true)
            assertEquals(listOf("route"), model.ids())
            assertEquals("route", model.lost("outing"))
            assertEquals("route", model.outlived(preview("outing", outing("outing", "route", covers = false)).summary))
            // Nothing is rewritten by either: the route's preview renews the row, which keeps its time.
            val savedAt =
                model.state.value.list!!
                    .single()
                    .savedAtMs
            model.renew(preview("route"))
            val row =
                model.state.value.list!!
                    .single()
            assertEquals("route", row.result?.id)
            assertEquals(savedAt, row.savedAtMs)
            // A route that the shown outing covers keeps its outing's row.
            model.set(preview("route"), false)
            model.set(preview("outing", outing("outing", "route", covers = true)), true)
            model.renew(
                preview("route") {
                    put(
                        "outings",
                        JSONArray().put(
                            JSONObject()
                                .put("id", "outing")
                                .put("covers_route", true)
                                .put("finish", "loop")
                                .put("total_m", 4210),
                        ),
                    )
                },
            )
            assertEquals(
                "outing",
                model.state.value.list!!
                    .single()
                    .result
                    ?.id,
            )
        }

    private fun walkers(id: String) = RoutesJson.preview(walkerPreviewBody(id))!!

    private suspend fun TestScope.guest(vararg saved: RoutePreview): Favourites {
        val model = model()
        model.signIn(Owners.GUEST)
        saved.forEach { assertNull(model.set(it, true)) }
        return model
    }

    @Test
    fun `a guest's marked routes are not credited to the walker whose route was saved last`() =
        runTest {
            val model = guest(preview("a"), walkers("w"))
            assertEquals(listOf("w", "a"), model.ids())
            assertEquals(
                "© Kartverket",
                model.state.value.notice
                    ?.attribution,
            )
            // Read again from the phone, and with none of the catalogue's left.
            val again = guest()
            again.load()
            assertEquals(
                "© Kartverket",
                again.state.value.notice
                    ?.attribution,
            )
            again.set(preview("a"), false)
            assertNull("walkers' alone have no source to credit", again.state.value.notice)
        }

    @Test
    fun `an account's list credits the catalogue only for what is of it`() =
        runTest {
            val model = model()
            model.signIn(mari)
            api.walkers += "w"
            api.of("mari") += listOf("w", "a")
            model.load()
            assertEquals(
                "© Kartverket",
                model.state.value.notice
                    ?.attribution,
            )
            api.of("mari") -= "a"
            model.load()
            assertEquals(listOf("w"), model.ids())
            assertNull(model.state.value.notice)

            // Nothing national is published: the server's one notice is then of nobody's.
            api.notice = walkerNotice(author = null, licence = "").toString()
            model.load()
            assertNull(model.state.value.notice)
        }

    @Test
    fun `a walker's favourite never gives way to itself, whatever the preview says it covers`() =
        runTest {
            val model = guest(walkers("w"))
            // As the server said it until it learned to say `covers_route`: the same id was then opened in its place without end.
            val unsaid = RoutesJson.preview(walkerPreviewBody("w").apply { getJSONObject("result").remove("covers_route") })!!
            assertNull(model.outlived(unsaid.summary))
            model.signIn(mari)
            api.walkers += "w"
            api.of("mari") += "w"
            model.load()
            api.calls.clear()
            assertNull(model.outlived(unsaid.summary))
            assertTrue("nor is the list read anew for it", api.calls.isEmpty())
        }

    @Test
    fun `a walker's route that has been taken back leaves neither its name nor its line on the phone`() =
        runTest {
            val model = guest(walkers("w"))
            assertTrue(store.read()!!.contains("Turen w"))
            assertNull(model.lost("w"))
            val lost =
                model.state.value.list!!
                    .single()
            assertTrue(lost.gone)
            assertNull(lost.name)
            val kept = store.read()!!
            assertFalse(kept, kept.contains("Turen w") || kept.contains("Kari Eksempel") || kept.contains("bounds"))
            // Published again and looked at: the row is made anew.
            model.renew(walkers("w"))
            assertEquals(
                "Turen w",
                model.state.value.list!!
                    .single()
                    .opens
                    ?.name,
            )
        }

    /** An older app kept the row of every favourite that was lost, also a walker's. */
    @Test
    fun `a walker's route that an older app marked as gone is emptied when the list is read`() =
        runTest {
            guest(preview("a"), walkers("w"))
            val rows = JSONArray(store.read())
            for (at in 0 until rows.length()) {
                val row = rows.getJSONObject(at)
                row.put("gone", true).put("name", row.getJSONObject("result").getString("name"))
            }
            store.write(rows.toString())

            val model = guest()
            model.load()
            val (walker, marked) = model.state.value.list!!
            assertEquals(Favourite("w", walker.savedAtMs, gone = true), walker)
            assertTrue("the catalogue's own may come back", marked.gone && marked.result != null)
            val kept = store.read()!!
            assertFalse(kept, kept.contains("Turen w") || kept.contains("Kari Eksempel"))
        }

    /** A model whose reading and writing wait for the test's clock, with the guest's list read. */
    private suspend fun TestScope.slowPhone(): Favourites {
        val model = Favourites(deps, backgroundScope, StandardTestDispatcher(testScheduler))
        model.signIn(Owners.GUEST)
        model.load()
        return model
    }

    @Test
    fun `the phone's list is written away from the press, and a change of owner meanwhile loses nothing`() =
        runTest {
            val model = slowPhone()
            model.set(preview("a"), true)
            assertTrue(model.has("a"))
            assertNull(store.read())
            model.signIn(mari)
            model.signIn(Owners.GUEST)
            model.load()
            assertEquals(listOf("a"), model.ids())
            model.set(preview("b"), true)
            runCurrent()
            assertEquals(listOf("b", "a"), kept())
        }

    @Test
    fun `a list that is still on its way to the file when everything is removed is not written`() =
        runTest {
            val model = slowPhone()
            model.set(preview("a"), true)
            model.wipe()
            runCurrent()
            assertNull(store.read())
        }

    @Test
    fun `a list that was being read when everything was removed is not kept`() =
        runTest {
            guestWith("a")
            val model = model()
            duringRead = { model.wipe() }
            model.signIn(Owners.GUEST)
            model.load()
            duringRead = {}
            // As "Remove everything" leaves it: the file gone, then the app a guest's again.
            store.write("[]")
            model.signIn(Owners.GUEST)
            model.load()
            assertEquals(emptyList<String>(), model.ids())
        }

    // ---- An account

    @Test
    fun `an account's list is read, and the star shows a press before the server has answered`() =
        runTest {
            api.of("mari").add("a")
            val model = model()
            model.signIn(mari)
            assertNull(model.ids())
            assertNull(model.load())
            assertEquals(listOf("a"), model.ids())
            assertTrue(model.has("a"))

            val answer = CompletableDeferred<Unit>()
            api.hold = answer
            val press = async { model.set(preview("b"), true) }
            runCurrent()
            assertTrue(model.has("b"))
            answer.complete(Unit)
            assertNull(press.await())
            assertEquals(listOf("b", "a"), model.ids())
            assertNull(model.set(preview("a"), false))
            assertEquals(listOf("b"), model.ids())
            assertEquals(listOf("b"), api.of("mari"))
            // Nothing of an account's is written to the phone.
            assertNull(store.read())
        }

    @Test
    fun `a press that does not reach the server is taken back and said`() =
        runTest {
            val model = model()
            model.signIn(mari)
            model.load()
            api.offline = true
            assertEquals(FavouriteTrouble.FAILED, model.set(preview("a"), true))
            assertFalse(model.has("a"))
            assertEquals(emptyList<String>(), model.ids())
        }

    @Test
    fun `a save and a removal whose answers are lost are settled by the list`() =
        runTest {
            val model = model()
            model.signIn(mari)
            model.load()
            api.lose = true
            assertNull(model.set(preview("a"), true))
            assertEquals(listOf("a"), model.ids())
            api.lose = true
            assertNull(model.set(preview("a"), false))
            assertEquals(emptyList<String>(), model.ids())
            assertEquals(listOf("PUT mari a", "GET mari", "DELETE mari a", "GET mari"), api.calls.drop(1))
        }

    @Test
    fun `what could not be settled is read again when there is a chance`() =
        runTest {
            val model = model()
            model.signIn(mari)
            model.load()
            // Carried out, the answer lost, and the list not to be read right after.
            val answer = CompletableDeferred<Unit>()
            api.hold = answer
            api.lose = true
            val press = async { model.set(preview("a"), true) }
            runCurrent()
            api.offline = true
            answer.complete(Unit)
            assertEquals(FavouriteTrouble.FAILED, press.await())
            assertFalse(model.has("a"))

            api.offline = false
            model.loadIfNeeded()
            assertTrue(model.has("a"))
            // And nothing is asked again once it is read.
            val asked = api.calls.size
            model.loadIfNeeded()
            assertEquals(asked, api.calls.size)
        }

    @Test
    fun `two quick presses end where the last one said, and the first says nothing`() =
        runTest {
            val model = model()
            model.signIn(mari)
            model.load()
            val answer = CompletableDeferred<Unit>()
            api.hold = answer
            val on = async { model.set(preview("a"), true) }
            runCurrent()
            val off = async { model.set(preview("a"), false) }
            runCurrent()
            assertFalse(model.has("a"))
            answer.complete(Unit)
            assertNull(on.await())
            assertNull(off.await())
            assertEquals(listOf("GET mari", "PUT mari a", "DELETE mari a"), api.calls)
            assertTrue(api.of("mari").isEmpty())
            assertFalse(model.has("a"))
        }

    @Test
    fun `a removal after a save whose answer was never read still goes to the server`() =
        runTest {
            val model = model()
            model.signIn(mari)
            model.load()
            val answer = CompletableDeferred<Unit>()
            api.hold = answer
            api.lose = true
            val on = async { model.set(preview("a"), true) }
            runCurrent()
            val off = async { model.set(preview("a"), false) }
            api.unreadable = true
            answer.complete(Unit)
            // The save's press was not the last: it says nothing, though it could not be settled.
            assertNull(on.await())
            assertNull(off.await())
            assertEquals(listOf("GET mari", "PUT mari a", "DELETE mari a"), api.calls)
            assertTrue(api.of("mari").isEmpty())
            assertFalse(model.has("a"))
        }

    @Test
    fun `an answer for an account that has been left is not shown to the next`() =
        runTest {
            api.of("mari").add("a")
            api.of("other").add("b")
            val model = model()
            model.signIn(mari)
            val answer = CompletableDeferred<Unit>()
            api.hold = answer
            val read = async { model.load() }
            runCurrent()
            model.signIn(Owners.GUEST)
            assertNull(model.ids())
            answer.complete(Unit)
            read.await()
            assertNull(model.ids())
            assertNull(model.state.value.account)
            model.load()
            assertEquals(emptyList<String>(), model.ids())

            model.signIn(other)
            assertNull(model.ids())
            model.load()
            assertEquals(listOf("b"), model.ids())
        }

    @Test
    fun `a press that is waiting when the account changes is not sent as the next one`() =
        runTest {
            val model = model()
            model.signIn(mari)
            model.load()
            val answer = CompletableDeferred<Unit>()
            api.hold = answer
            val first = async { model.set(preview("a"), true) }
            runCurrent()
            val second = async { model.set(preview("b"), true) }
            runCurrent()
            model.signIn(other)
            model.load()
            answer.complete(Unit)
            assertNull(first.await())
            assertNull(second.await())
            assertFalse(api.calls.any { it.endsWith(" b") })
            assertEquals(emptyList<String>(), model.ids())
            assertFalse(model.has("a"))
        }

    @Test
    fun `nothing is asked while a walk is recorded, and the list is not called unreadable`() =
        runTest {
            val model = model()
            model.signIn(mari)
            walking = true
            assertEquals(FavouriteTrouble.HELD, model.load())
            assertNull(model.state.value.unread)
            assertEquals(FavouriteTrouble.HELD, model.set(preview("a"), true))
            walking = null
            assertEquals(FavouriteTrouble.FAILED, model.set(preview("a"), true))
            assertTrue(api.calls.isEmpty())
        }

    @Test
    fun `a list that cannot be read is said so, and a full one and a refused token are told apart`() =
        runTest {
            val model = model()
            model.signIn(mari)
            api.refusal = refusal(503, "api.error.catalogue_unavailable")
            assertEquals(FavouriteTrouble.UNAVAILABLE, model.load())
            assertEquals(FavouriteTrouble.UNAVAILABLE, model.state.value.unread)
            assertNull(model.ids())
            api.refusal = null
            model.loadIfNeeded()
            assertNull(model.state.value.unread)

            api.refusal = refusal(422, "api.error.favourites_full")
            assertEquals(FavouriteTrouble.FULL, model.set(preview("a"), true))
            assertFalse(model.has("a"))
            assertTrue(refusals.isEmpty())

            api.refusal = refusal(401, "api.error.account_deleted")
            assertEquals(FavouriteTrouble.REFUSED, model.set(preview("a"), true))
            api.refusal = refusal(401, "Unauthenticated.")
            assertEquals(FavouriteTrouble.REFUSED, model.load())
            assertEquals(listOf(mari to true, mari to false), refusals)
        }

    @Test
    fun `an answer that never comes is given up after a while`() =
        runTest {
            val model = model()
            model.signIn(mari)
            api.hold = CompletableDeferred()
            val read = async { model.load() }
            advanceTimeBy(15_001)
            assertEquals(FavouriteTrouble.FAILED, read.await())
        }

    /** A reading context whose work waits until a test runs it, in the order the test likes. */
    private class Held : CoroutineDispatcher() {
        val waiting = mutableListOf<Runnable>()

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            waiting += block
        }

        fun run(at: Int = 0) = waiting.removeAt(at).run()
    }

    private fun TestScope.drain(reading: Held) {
        runCurrent()
        while (reading.waiting.isNotEmpty()) {
            reading.run()
            runCurrent()
        }
    }

    @Test
    fun `a first reading that waited behind another while everything was removed does not ask for the store`() =
        runTest {
            guestWith("a")
            val reading = Held()
            val model = Favourites(deps, backgroundScope, reading)
            model.signIn(Owners.GUEST)
            val asked = storeAsked
            launch { model.load() }
            launch { model.load() }
            runCurrent()
            model.wipe()
            drain(reading)
            assertEquals(asked + 1, storeAsked)
            // The erase takes the file, and the app is a guest's again.
            store.write("[]")
            model.signIn(Owners.GUEST)
            launch { model.load() }
            drain(reading)
            assertEquals(emptyList<String>(), model.ids())
        }

    @Test
    fun `of two lists on their way to the file the later is kept, whichever text is made first`() =
        runTest {
            val reading = Held()
            val model = Favourites(deps, backgroundScope, reading)
            model.signIn(Owners.GUEST)
            launch { model.load() }
            drain(reading)
            model.set(preview("a"), true)
            model.set(preview("b"), true)
            runCurrent()
            reading.run(1)
            runCurrent()
            reading.run(0)
            runCurrent()
            assertEquals(listOf("b", "a"), kept())
        }

    @Test
    fun `a lost answer whose list is then refused is told as the refusal, which is passed on`() =
        runTest {
            val model = model()
            model.signIn(mari)
            model.load()
            val answer = CompletableDeferred<Unit>()
            api.hold = answer
            api.lose = true
            val press = async { model.set(preview("a"), true) }
            runCurrent()
            api.refusal = refusal(401, "Unauthenticated.")
            answer.complete(Unit)
            assertEquals(FavouriteTrouble.REFUSED, press.await())
            assertEquals(listOf(mari to false), refusals)
        }

    /** A press of Mari's whose `401` waits while [meanwhile] happens to the login. */
    private suspend fun TestScope.lateRefusal(meanwhile: Favourites.() -> Unit) {
        val model = model()
        model.signIn(mari)
        model.load()
        val answer = CompletableDeferred<Unit>()
        api.hold = answer
        api.refusal = refusal(401, "Unauthenticated.")
        val press = async { model.set(preview("a"), true) }
        runCurrent()
        model.meanwhile()
        answer.complete(Unit)
        press.await()
    }

    @Test
    fun `a token refused after its account was logged out of is not said of the one who is there now`() =
        runTest {
            lateRefusal { signIn(Owners.GUEST) }
            assertEquals(emptyList<Pair<Owner, Boolean>>(), refusals)
        }

    @Test
    fun `a token refused after the same account has logged in again does not end the new session`() =
        runTest {
            lateRefusal {
                signIn(Owners.GUEST)
                login = Login("mari-again", mari)
                setOwner(mari)
            }
            assertEquals(emptyList<Pair<Owner, Boolean>>(), refusals)
        }

    @Test
    fun `a token that is no longer the stored one is not said, though the model saw no log out`() =
        runTest {
            lateRefusal { login = Login("mari-again", mari) }
            assertEquals(emptyList<Pair<Owner, Boolean>>(), refusals)
        }

    @Test
    fun `a token refused after everything was removed does not have the login read again`() =
        runTest {
            var before = 0
            lateRefusal {
                wipe()
                before = loginReads
            }
            // Reading it would make the app's graph anew, with a database that is about to be closed.
            assertEquals(before, loginReads)
            assertEquals(emptyList<Pair<Owner, Boolean>>(), refusals)
        }

    @Test
    fun `nothing is sent with a stored login that is already another account's`() =
        runTest {
            val model = guestWith("g")
            model.signIn(mari)
            // The login on the device has changed before the model is told whose the app is.
            login = Login("other", other)
            model.load()
            model.set(preview("a"), true)
            model.set(preview("a"), false)
            model.remove("a")
            assertEquals(FavouriteTrouble.FAILED, model.move(mari, listOf("g")))
            assertEquals(emptyList<String>(), api.calls)
            assertNull(model.state.value.account)
            assertEquals(listOf("g"), kept())
        }

    // ---- The sign-in's question and the move

    private suspend fun TestScope.guestWith(vararg ids: String): Favourites {
        val model = model()
        model.signIn(Owners.GUEST)
        ids.forEach { model.set(preview(it), true) }
        return model
    }

    @Test
    fun `a sign-in asks about what was saved since the account was last asked, and not about gone ones`() =
        runTest {
            val model = guestWith("a", "b", "c")
            model.lost("b")
            val asked = askableFavourites(store.read(), null)!!
            assertEquals(listOf("c", "a"), asked.ids)
            assertNull(askableFavourites(store.read(), asked.untilMs))
            model.set(preview("d"), true)
            assertEquals(listOf("d"), askableFavourites(store.read(), asked.untilMs)!!.ids)
        }

    @Test
    fun `a move takes from the phone only what the server has answered for`() =
        runTest {
            val model = guestWith("a", "b")
            api.goneIds += "a"
            model.signIn(mari)
            assertNull(model.move(mari, listOf("b", "a")))
            assertEquals(listOf("b"), api.of("mari"))
            // The one the catalogue shows nothing of stays, to be removed by hand.
            val left = FavouritesJson.read(store.read()).single()
            assertEquals("a", left.id)
            assertTrue(left.gone)
        }

    @Test
    fun `a move whose answer is lost keeps everything, and asking again doubles nothing`() =
        runTest {
            val model = guestWith("a", "b")
            model.signIn(mari)
            api.lose = true
            assertEquals(FavouriteTrouble.FAILED, model.move(mari, listOf("b", "a")))
            assertEquals(listOf("b", "a"), kept())
            assertNull(model.move(mari, listOf("b", "a")))
            assertEquals(emptyList<String>(), kept())
            assertEquals(listOf("b", "a"), api.of("mari"))
        }

    @Test
    fun `a move that is refused or cannot be sent keeps everything`() =
        runTest {
            val model = guestWith("a")
            model.signIn(mari)
            api.refusal = refusal(422, "api.error.favourites_full")
            assertEquals(FavouriteTrouble.FULL, model.move(mari, listOf("a")))
            api.refusal = null
            api.offline = true
            assertEquals(FavouriteTrouble.FAILED, model.move(mari, listOf("a")))
            api.offline = false
            walking = true
            assertEquals(FavouriteTrouble.HELD, model.move(mari, listOf("a")))
            walking = false
            // The yes was Mari's, and nobody else's.
            model.signIn(other)
            assertEquals(FavouriteTrouble.FAILED, model.move(mari, listOf("a")))
            assertEquals(listOf("a"), kept())
            assertTrue(api.of("other").isEmpty())
        }

    @Test
    fun `a move answered after a log out still takes them from the phone, and remove everything is not undone`() =
        runTest {
            val model = guestWith("a")
            model.signIn(mari)
            val answer = CompletableDeferred<Unit>()
            api.hold = answer
            val move = async { model.move(mari, listOf("a")) }
            runCurrent()
            model.signIn(Owners.GUEST)
            answer.complete(Unit)
            assertNull(move.await())
            assertEquals(emptyList<String>(), kept())

            model.set(preview("b"), true)
            model.signIn(mari)
            val later = CompletableDeferred<Unit>()
            api.hold = later
            val second = async { model.move(mari, listOf("b")) }
            runCurrent()
            model.wipe()
            store.write("[]")
            later.complete(Unit)
            // Not "moved": nothing may be written of it, the mark of what was asked neither.
            assertEquals(FavouriteTrouble.WIPED, second.await())
            assertEquals("[]", store.read())
            assertNull(model.ids())
        }

    // ---- What is read

    @Test
    fun `a list of another shape is not used at all, while the phone's keeps what it can`() {
        val good = JSONObject().put("id", "a").put("saved_at", "2026-12-24T10:15:00.123Z").put("result", routeBody("a"))
        val gone =
            JSONObject()
                .put("id", "b")
                .put("saved_at", "2026-12-20T08:00:00.000Z")
                .put("gone", true)
                .put("number", "12")
        val bad = JSONObject().put("id", "c").put("saved_at", "yesterday")
        val listed = FavouritesJson.list(JSONObject().put("favourites", JSONArray(listOf(good, gone))))!!
        assertEquals(listOf("a", "b"), listed.favourites.map { it.id })
        assertNull(listed.favourites[1].result)
        assertEquals("12", listed.favourites[1].number)
        assertNull(listed.notice)
        assertNull(FavouritesJson.list(JSONObject().put("favourites", JSONArray(listOf(good, bad)))))
        assertNull(FavouritesJson.list(JSONObject()))
        assertEquals(listOf("a"), FavouritesJson.read(JSONArray(listOf(bad, good)).toString()).map { it.id })
        assertTrue(FavouritesJson.read("not a list").isEmpty())
    }
}
