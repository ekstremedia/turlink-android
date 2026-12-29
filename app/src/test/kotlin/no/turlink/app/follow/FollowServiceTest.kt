package no.turlink.app.follow

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteCantOpenDatabaseException
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import no.turlink.app.R
import no.turlink.app.UncaughtErrors
import no.turlink.app.account.AccountViewModel
import no.turlink.app.recording.FakeFeed
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.MemorySettingsStore
import no.turlink.app.recording.MemoryStores
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.recording.TestClock
import no.turlink.app.recording.WalkStore
import no.turlink.app.recording.service.Position
import no.turlink.app.recording.service.RecordingHost
import no.turlink.app.routes.MarkedRoute
import no.turlink.app.sync.FakeServer
import no.turlink.app.sync.Login
import no.turlink.app.sync.LoginSource
import no.turlink.app.sync.loginOf
import no.turlink.app.trips.CachedRoute
import no.turlink.app.trips.FollowAim
import no.turlink.app.trips.Guide
import no.turlink.app.trips.MemoryTripsCache
import no.turlink.app.trips.ServerTrack
import no.turlink.app.trips.TripsCache
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import java.time.Duration

/**
 * The foreground service on the real [FollowService] with a position of the tests' own (D35): it survives a kill (a start with no
 * intent takes the route that is flagged), a second Follow is a second start of the same service and never a stop, Stop clears the
 * flag, and **a service that cannot go on says so and goes** (the position stopped coming: the person is told, no "0 km left" stays).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FollowServiceTest {
    @get:Rule
    val errors = UncaughtErrors()

    private val app: Application = ApplicationProvider.getApplicationContext()
    private val cache = MemoryTripsCache()
    private val stores = MemoryStores()

    @Before
    fun setUp() {
        FollowHost.clear()
        install(cache)
    }

    /** Who is signed in, and with nobody the account whose login ended by itself. */
    private var login: Login? = null
    private var ended: Owner? = null

    private fun install(
        cache: TripsCache,
        walks: WalkStore = stores.walks,
        source: LoginSource = loginOf({ login }, { ended }),
    ) = RecordingGraph.install(
        RecordingGraph(
            walks = walks,
            queue = stores.queue,
            originals = stores.originals,
            settings = MemorySettingsStore(),
            login = source,
            api = FakeServer(),
            clock = TestClock(),
            io = Dispatchers.Unconfined,
            tripsCache = cache,
        ),
    )

    @After
    fun tearDown() {
        // One that lives on hears the walks of every test after this one.
        services.forEach { it.onDestroy() }
        FollowService.positions = {
            no.turlink.app.recording.service
                .PositionSource(it)
                .positions()
        }
        FollowHost.clear()
        RecordingGraph.install(null)
    }

    /** A line due north from (10, 60), 100 m between points, ten legs: about 1 km. */
    private fun route(
        uuid: String,
        name: String = "Fjelltur",
    ): CachedRoute {
        val step = 100.0 / 111_195.0
        return CachedRoute(
            uuid,
            name,
            1,
            1000.0,
            null,
            null,
            ServerTrack(
                List(11) {
                    10.0
                },
                List(11) { 60.0 + it * step },
                List(11) { null },
                listOf(0),
            ),
        )
    }

    private fun at(index: Int) = Position(LatLon(60.0 + index * 100.0 / 111_195.0, 10.0), null, null)

    /** A position that says [fixes] and then waits, as a provider does. */
    private fun fixes(vararg fixes: Position): (Context) -> Flow<Position> =
        {
            flow {
                fixes.forEach { emit(it) }
                awaitCancellation()
            }
        }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private val services = mutableListOf<FollowService>()

    private fun started(): FollowService = Robolectric.setupService(FollowService::class.java).also { services += it }

    private fun FollowService.command(action: String? = FollowService.ACTION_FOLLOW): Int {
        val intent = action?.let { Intent(app, FollowService::class.java).setAction(it) }
        return onStartCommand(intent, 0, 1).also { idle() }
    }

    private fun notification(id: Int) = shadowOf(app.getSystemService(NotificationManager::class.java)).getNotification(id)

    /** How far the end of the route is from the last position. */
    private fun toEnd() =
        FollowHost.state.value
            ?.seen
            ?.along
            ?.toEndM ?: 0.0

    private fun text(id: Int) = notification(id).extras.getCharSequence("android.text")?.toString()

    private fun title(id: Int) = notification(id).extras.getCharSequence("android.title")?.toString()

    @Test
    fun `a start with no intent, as the system makes it after a kill, takes the route that is flagged and follows it`() {
        runBlocking { cache.follow(Owners.GUEST, route("t1")) }
        FollowService.positions = fixes(at(2))
        val service = started()
        assertEquals("sticky: the system starts it again after a kill", android.app.Service.START_STICKY, service.command(null))
        assertEquals("t1", FollowHost.state.value?.uuid)
        assertEquals(800.0, toEnd(), 5.0)
    }

    @Test
    fun `an account's route is known as its own, when it is started and when the system starts it again after a kill`() {
        login = Login("synthetic-token", MARIS)
        runBlocking { cache.follow(MARIS, route("t1")) }
        FollowService.positions = fixes(at(2))
        for (action in listOf(FollowService.ACTION_FOLLOW, null)) {
            FollowHost.clear()
            FollowHost.owner = Owners.GUEST

            started().command(action)

            assertEquals("t1", FollowHost.state.value?.uuid)
            assertEquals("the map asks whose it is when it opens", MARIS, FollowHost.owner)
        }
    }

    @Test
    fun `a route whose login ended on the way is taken up after a kill, stays its account's, and Stop clears it`() {
        ended = MARIS
        runBlocking { cache.follow(MARIS, route("t1")) }
        FollowService.positions = fixes(at(2))
        val service = started()
        service.command(null)
        assertEquals("t1", FollowHost.state.value?.uuid)
        assertEquals(MARIS, FollowHost.owner)

        service.command(FollowService.ACTION_STOP)
        assertNull(runBlocking { cache.followed(MARIS) })
    }

    @Test
    fun `a route left by a log out, by an earlier version or by another account is not taken up for a guest`() {
        runBlocking { cache.follow(MARIS, route("t1")) }
        FollowService.positions = fixes(at(2))
        for (other in listOf(null, "a2")) {
            ended = other
            started().command(null)
            assertNull(FollowHost.state.value)
        }
    }

    @Test
    fun `a guest's own route goes before the one of an ended login, and Stop leaves neither behind`() {
        ended = MARIS
        runBlocking {
            cache.follow(MARIS, route("t1"))
            cache.follow(Owners.GUEST, route("t2"))
        }
        FollowService.positions = fixes(at(2))
        val service = started()
        service.command()
        assertEquals("t2", FollowHost.state.value?.uuid)
        assertEquals(Owners.GUEST, FollowHost.owner)

        service.command(FollowService.ACTION_STOP)
        assertNull(runBlocking { cache.followed(Owners.GUEST) })
        assertNull(runBlocking { cache.followed(MARIS) })
    }

    /** Runs [sending] while a log out sends what is queued. */
    private fun whileSending(sending: suspend () -> Unit) =
        install(
            cache,
            object : WalkStore by stores.walks {
                override suspend fun walks(owner: Owner) = stores.walks.walks(owner).also { sending() }
            },
        )

    private fun stopsAsked() = generateSequence { shadowOf(app).nextStartedService }.count { it.action == FollowService.ACTION_STOP }

    @Test
    fun `a log out ends the route before it sends anything`() {
        login = Login("synthetic-token", MARIS)
        runBlocking { cache.follow(MARIS, route("t1")) }
        FollowService.positions = fixes(at(2))
        started().command()
        val during = mutableListOf<Any?>()
        whileSending {
            during += FollowHost.state.value
            during += cache.followed(MARIS)
        }

        runBlocking { AccountViewModel.leave(app) }

        assertEquals(setOf(null), during.toSet())
        assertEquals(1, stopsAsked())
    }

    /** The map writes the route to the device and asks for the service, which begins when the system gets to it. */
    @Test
    fun `a Follow that begins while the log out sends is ended when it has sent, and when the sending is given up`() {
        login = Login("synthetic-token", MARIS)
        for (hangs in listOf(false, true)) {
            whileSending {
                cache.follow(MARIS, route("t1"))
                if (hangs) awaitCancellation()
            }

            runBlocking { withTimeoutOrNull(500) { AccountViewModel.leave(app) } }

            assertNull("no flag for a restart to find", runBlocking { cache.followed(MARIS) })
            assertEquals("the service that begins is told to end", 1, stopsAsked())
        }
    }

    @Test
    fun `a log out with nothing followed starts no service to end it`() {
        login = Login("synthetic-token", MARIS)

        runBlocking { AccountViewModel.leave(app) }

        assertEquals(0, stopsAsked())
    }

    @Test
    fun `Stop clears the flag, the bar and the service, so that a restart does not bring the route back`() {
        runBlocking { cache.follow(Owners.GUEST, route("t1")) }
        FollowService.positions = fixes(at(2))
        val service = started()
        service.command()
        assertNotNull(FollowHost.state.value)
        assertEquals(android.app.Service.START_NOT_STICKY, service.command(FollowService.ACTION_STOP))
        assertNull(FollowHost.state.value)
        assertNull("the flag is cleared", runBlocking { cache.followed(Owners.GUEST) })
        assertTrue(shadowOf(service).isStoppedBySelf)
        // The restart that follows has nothing to follow, and says nothing.
        val again = started()
        again.command(null)
        assertNull(FollowHost.state.value)
    }

    @Test
    fun `the notification's Stop is told as the person's, and the app's own end of a follow is not`() {
        runBlocking { cache.follow(Owners.GUEST, route("t1")) }
        FollowService.positions = fixes(at(2))
        var heard = 0
        val listening = CoroutineScope(Dispatchers.Unconfined).launch { FollowHost.personStops.collect { heard++ } }
        try {
            val service = started()
            service.command()
            val pressed =
                shadowOf(
                    notification(4201)
                        .actions
                        .single()
                        .actionIntent,
                ).savedIntent

            service.command(FollowService.ACTION_STOP)
            assertEquals("as the app stops it", 0, heard)

            service.onStartCommand(pressed, 0, 2)
            idle()
            assertEquals(1, heard)
        } finally {
            listening.cancel()
        }
    }

    @Test
    fun `a route that cannot be read, for the storage is full, is told and leaves no service standing`() {
        install(
            object : TripsCache by cache {
                override suspend fun followed(owner: Owner): CachedRoute? = throw SQLiteCantOpenDatabaseException("unable to open")

                override suspend fun stopFollowing(owner: Owner) = throw SQLiteCantOpenDatabaseException("unable to open")
            },
        )
        val service = started()

        // As the system starts it again after a kill.
        service.command(null)

        assertEquals(FollowEvent.FAILED, FollowHost.lastEvent.value)
        assertNull(FollowHost.state.value)
        assertTrue(shadowOf(service).isStoppedBySelf)
        errors.none()
    }

    @Test
    fun `any other read the storage refuses under it does not end the app either, which may be recording a walk`() {
        install(cache, source = { throw IOException("unable to open the database file") })

        started().command(null)

        errors.none()
    }

    /** Seen on a busy emulator: the bar stayed for good, with no service behind it. */
    @Test
    fun `a position that comes while Stop waits for the device does not bring the bar back`() {
        val written = CompletableDeferred<Unit>()
        install(
            object : TripsCache by cache {
                override suspend fun stopFollowing(owner: Owner) {
                    written.await()
                    cache.stopFollowing(owner)
                }
            },
        )
        runBlocking { cache.follow(Owners.GUEST, route("t1")) }
        val walk = Channel<Position>(Channel.UNLIMITED)
        FollowService.positions = { walk.consumeAsFlow() }
        val service = started()
        service.command()
        walk.trySend(at(2))
        idle()
        assertNotNull(FollowHost.state.value)

        service.command(FollowService.ACTION_STOP)
        walk.trySend(at(3))
        idle()
        assertNull("while the flag is being cleared", FollowHost.state.value)
        written.complete(Unit)
        idle()
        assertNull(FollowHost.state.value)
        assertNull("the flag is cleared", runBlocking { cache.followed(Owners.GUEST) })
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun `a second Follow takes the other route in the same service, which neither stops nor leaves the foreground`() {
        runBlocking { cache.follow(Owners.GUEST, route("t1")) }
        FollowService.positions = fixes(at(2))
        val service = started()
        service.command()
        assertEquals("t1", FollowHost.state.value?.uuid)
        runBlocking { cache.follow(Owners.GUEST, route("t2", "Annen")) }
        service.command()
        assertEquals("t2", FollowHost.state.value?.uuid)
        assertFalse("not stopped", shadowOf(service).isStoppedBySelf)
        assertNotNull("still the ongoing notification", notification(4201))
    }

    @Test
    fun `the ongoing notification waits before the first position, and says the bar's own text after it`() {
        runBlocking { cache.follow(Owners.GUEST, route("t1")) }
        val service = started()
        FollowService.positions = { flow { awaitCancellation() } }
        service.command()
        assertEquals(app.getString(R.string.map_status_waiting), text(4201))
        FollowService.positions = fixes(at(2))
        service.command()
        assertEquals(app.getString(R.string.map_follow_on_route), text(4201))
    }

    @Test
    fun `with a walk recorded there is one notification for both, and the route has its own again when the walk is over`() {
        runBlocking { cache.follow(Owners.GUEST, route("t1")) }
        FollowService.positions = fixes(at(2))
        val service = started()
        service.command()
        assertNotNull(notification(4201))

        val scope = CoroutineScope(Dispatchers.Unconfined)
        val recorder = RecordingGraph.get(app).newRecorder(FakeFeed(), scope)
        RecordingHost.attach(recorder)
        try {
            runBlocking {
                recorder.start()
                recorder.idle()
            }
            idle()
            assertEquals(4101, shadowOf(service).lastForegroundNotificationId)
            assertEquals(app.getString(R.string.map_follow_on_route), text(4101))
            // A second Follow meanwhile stands on the same one.
            service.command()
            assertEquals(4101, shadowOf(service).lastForegroundNotificationId)

            // The system may refuse to change it while the app is out of sight: the numbers of the finished walk do not stay all the same.
            shadowOf(service).setThrowInStartForeground(IllegalStateException("not now"))
            RecordingHost.detach(recorder)
            idle()
            assertEquals(app.getString(R.string.map_follow_notify_ongoing_title), title(4101))
            assertEquals(app.getString(R.string.map_follow_on_route), text(4101))
            shadowOf(service).setThrowInStartForeground(null)
            RecordingHost.attach(recorder)
            idle()

            RecordingHost.detach(recorder)
            idle()
            assertEquals(4201, shadowOf(service).lastForegroundNotificationId)
            assertEquals(app.getString(R.string.map_follow_on_route), text(4201))
        } finally {
            RecordingHost.detach(recorder)
            scope.cancel()
        }
    }

    @Test
    fun `a walk that ends after the following was taken away does not open the storage anew`() {
        runBlocking { cache.follow(Owners.GUEST, route("t1")) }
        FollowService.positions = fixes(at(2))
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val recorder = RecordingGraph.current()!!.newRecorder(FakeFeed(), scope)
        RecordingHost.attach(recorder)
        try {
            runBlocking {
                recorder.start()
                recorder.idle()
            }
            started().command()
            // As "Remove everything" does: the service is told to end, and has not ended yet.
            FollowHost.clear()
            RecordingGraph.install(null)
            runBlocking { recorder.dropAny() }
            idle()
            assertNull(RecordingGraph.current())
        } finally {
            RecordingHost.detach(recorder)
            scope.cancel()
        }
    }

    @Test
    fun `with no position for half a minute the bar and the notification say so, until the next one`() {
        runBlocking { cache.follow(Owners.GUEST, route("t1")) }
        val walk = Channel<Position>(Channel.UNLIMITED)
        FollowService.positions = { walk.consumeAsFlow() }
        started().command()
        walk.trySend(at(2))
        idle()
        assertEquals(false, FollowHost.state.value?.lost)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(FollowService.LOST_MS))
        assertEquals(true, FollowHost.state.value?.lost)
        assertEquals(app.getString(R.string.map_follow_no_position), text(4201))
        walk.trySend(at(2))
        idle()
        assertEquals(app.getString(R.string.map_follow_on_route), text(4201))
    }

    @Test
    fun `a position that stops coming ends the following, clears the flag, and the person is told`() {
        runBlocking { cache.follow(Owners.GUEST, route("t1")) }
        // The permission was taken away: the provider closes its flow.
        FollowService.positions = { flow { } }
        val service = started()
        service.command()
        assertNull("no bar of a route nobody follows", FollowHost.state.value)
        assertEquals(FollowEvent.FAILED, FollowHost.lastEvent.value)
        assertNull(runBlocking { cache.followed(Owners.GUEST) })
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertEquals(app.getString(R.string.map_follow_failed), text(4204))
    }

    @Test
    fun `a flagged route that the device cannot follow is no following`() {
        val broken = route("t1").copy(track = ServerTrack(listOf(10.0), listOf(60.0), listOf(null), listOf(0)))
        runBlocking { cache.follow(Owners.GUEST, broken) }
        FollowService.positions = fixes(at(2))
        val service = started()
        service.command()
        assertNull(FollowHost.state.value)
        assertNull(runBlocking { cache.followed(Owners.GUEST) })
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

    /** Beside the third point of the route, about 110 m to the east. */
    private val beside = at(2).copy(at = LatLon(at(2).at.lat, 10.002))

    @Test
    fun `leaving the route is an alert for whoever asked to be told, and it goes when they are back or no longer ask`() {
        runBlocking { cache.follow(Owners.GUEST, route("t1")) }
        val walk = Channel<Position>(Channel.UNLIMITED)
        FollowService.positions = { walk.consumeAsFlow() }
        started().command()

        fun go(vararg to: Position) = to.forEach { walk.trySend(it) }.also { idle() }
        go(at(2), beside, beside, beside)
        assertNull("nobody asked", notification(4202))
        go(at(2), at(2), at(2))

        FollowHost.ask(FollowAsk.Tell(true))
        idle()
        go(beside, beside, beside)
        assertTrue(text(4202), text(4202)!!.contains("m to the route"))
        assertEquals(FollowEvent.STRAYED, FollowHost.lastEvent.value)
        go(at(2), at(2), at(2))
        assertNull(notification(4202))
        assertEquals(FollowEvent.RETURNED, FollowHost.lastEvent.value)

        go(beside, beside, beside)
        assertNotNull(notification(4202))
        FollowHost.ask(FollowAsk.Tell(false))
        idle()
        assertNull(notification(4202))
    }

    @Test
    fun `a goal is chosen from the sheet, is there after a kill, and goes from the device too when it is reached`() {
        runBlocking { cache.follow(Owners.GUEST, route("t1")) }
        FollowService.positions = fixes(at(2))
        started().command()
        FollowHost.ask(FollowAsk.Aim(Guide.Goal.End))
        idle()
        val asked = FollowAim(Guide.Goal.End, tell = true)
        assertEquals(asked, FollowHost.state.value?.aim)
        assertEquals(asked, runBlocking { cache.followed(Owners.GUEST) }!!.aim)
        assertEquals(app.getString(R.string.map_follow_to_end, "800\u00a0m"), text(4201))

        FollowHost.clear()
        FollowService.positions = fixes(at(8), at(9), at(10))
        started().command(null)
        assertEquals(FollowEvent.REACHED, FollowHost.lastEvent.value)
        assertEquals(FollowAim.NONE, FollowHost.state.value?.aim)
        assertEquals(FollowAim.NONE, runBlocking { cache.followed(Owners.GUEST) }!!.aim)
    }

    @Test
    fun `coming to the end is no arrival, and it ends in silence once they have been away from it for a while`() {
        runBlocking { cache.follow(Owners.GUEST, route("t1")) }
        val walk = Channel<Position>(Channel.UNLIMITED)
        FollowService.positions = { walk.consumeAsFlow() }
        val service = started()
        service.command()
        val home = at(10).copy(at = LatLon(at(10).at.lat, 10.002))
        (0..10).forEach { walk.trySend(at(it)) }
        repeat(3) { walk.trySend(home) }
        idle()
        assertNull(FollowHost.lastEvent.value)
        assertNotNull(FollowHost.state.value)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(FollowSession.OVER_MS))
        walk.trySend(home)
        idle()
        assertNull(FollowHost.state.value)
        assertNull(runBlocking { cache.followed(Owners.GUEST) })
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertNull("nothing failed", notification(4204))
    }

    @Test
    fun `a marked route far away says how far it is, on the notification too, and nothing to have strayed from`() {
        val kept = route("x").let { it.copy(uuid = "route-m", marked = MarkedRoute("m")) }
        runBlocking { cache.follow(Owners.GUEST, kept) }
        FollowService.positions = fixes(at(-20))
        started().command()
        assertEquals(app.getString(R.string.map_follow_to_route, "2.0\u00a0km"), text(4201))
        assertNull(notification(4202))
    }

    private companion object {
        const val MARIS: Owner = "a1"
    }
}
