package no.turlink.app.warnings

import android.Manifest
import android.app.Application
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import no.turlink.app.account.AndroidLocalData
import no.turlink.app.follow.FollowHost
import no.turlink.app.follow.FollowService
import no.turlink.app.recording.Clock
import no.turlink.app.recording.FakeFeed
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.MemorySettingsStore
import no.turlink.app.recording.MemoryStores
import no.turlink.app.recording.Owners
import no.turlink.app.recording.Phase
import no.turlink.app.recording.RecordingGraph
import no.turlink.app.recording.TestClock
import no.turlink.app.recording.fixAt
import no.turlink.app.recording.service.Position
import no.turlink.app.recording.service.RecordingService
import no.turlink.app.sync.FakeServer
import no.turlink.app.sync.Reply
import no.turlink.app.trips.CachedRoute
import no.turlink.app.trips.MemoryTripsCache
import no.turlink.app.trips.ServerTrack
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The warnings kept through a walk on the process's own wiring (map-screen R52, R23): the two services that have a walk, the
 * device's file, a killed process, "Remove everything" and a deleted account.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WarningsKeptWiringTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val file get() = File(app.noBackupFilesDir, KEPT_WARNINGS_FILE)
    private val stores = MemoryStores()
    private val cache = MemoryTripsCache()
    private val clock = TestClock(NOW)
    private val asked = mutableListOf<String>()
    private var network = true
    private var throwing = false
    private val scopes = mutableListOf<CoroutineScope>()

    private val api =
        object : WarningsApi {
            override suspend fun list(etag: String?) = serve("list") { answerList() }

            override suspend fun shapes(hash: String) = serve("shapes/$hash") { shapesJson() }

            override suspend fun texts(
                source: Source,
                language: WarningLanguage,
                etag: String?,
            ): Reply {
                val reply = serve("texts/${source.wire}/${language.wire}") { textsJson(savedAvalanche()) }
                check(!throwing) { "a fault of the warnings' own" }
                return reply
            }
        }

    private fun serve(
        address: String,
        body: () -> org.json.JSONObject,
    ): Reply {
        asked += address
        return if (network) Reply(200, body(), maxAgeS = 300) else Reply(0)
    }

    private fun graph(
        store: WarningStore = deviceWarningStore(app),
        clock: Clock = this.clock,
    ): RecordingGraph =
        RecordingGraph(
            walks = stores.walks,
            queue = stores.queue,
            originals = stores.originals,
            settings = MemorySettingsStore(),
            login = { null },
            api = FakeServer(),
            clock = clock,
            io = Dispatchers.Unconfined,
            tripsCache = cache,
            lang = { "nn" },
            warningsApi = api,
            warningStore = store,
        )

    @Before
    fun fresh() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().build())
        FollowHost.clear()
        file.delete()
    }

    private var followed: FollowService? = null

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
        // One that lives on hears the walks of every test after this one.
        followed?.onDestroy()
        FollowService.positions = {
            no.turlink.app.recording.service
                .PositionSource(it)
                .positions()
        }
        FollowHost.clear()
        RecordingGraph.install(null)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** The store and the parsing work on threads of their own: the main looper is run until [done]. */
    private fun until(
        what: String,
        done: () -> Boolean,
    ) {
        repeat(1_000) {
            idle()
            if (done()) return
            Thread.sleep(5)
        }
        throw AssertionError("$what did not happen; asked: $asked")
    }

    private fun walk(graph: RecordingGraph): CoroutineScope {
        val scope = CoroutineScope(Dispatchers.Main).also { scopes += it }
        scope.launch { graph.warnings.walk() }
        return scope
    }

    private fun kept(graph: RecordingGraph) {
        walk(graph)
        until("the copy") { file.exists() && file.readText().contains("\"texts\":{\"avalanche\"") }
    }

    @Test
    fun `after a killed process a new graph with no network shows the copy as old`() {
        kept(graph())
        assertTrue("texts/avalanche/nb" in asked)
        // The process is gone: nothing of the first graph is told of it.
        scopes.forEach { it.cancel() }
        idle()
        network = false
        val again = graph()
        RecordingGraph.install(again)

        again.warnings.need()
        again.warnings.use(true)
        until("the old warnings") { again.warnings.shown.value.avalanche.state == SourceState.OLD }

        assertEquals(NOW, again.warnings.shown.value.avalanche.fetched)
        var texts: Texts<AvalancheText>? = null
        walk(again).launch { texts = again.warnings.avalancheTexts(WarningLanguage.NB) }
        until("the whole warnings") { texts != null }
        assertEquals(SourceState.OLD, texts!!.state)
    }

    @Test
    fun `R23 remove everything from this device removes the copy, and the old graph writes no more`() {
        val graph = graph()
        RecordingGraph.install(graph)
        kept(graph)

        AndroidLocalData(app).eraseEverything()
        assertFalse(file.exists())

        clock.ms += EVERY_MS
        graph.warnings.beat()
        walk(graph)
        repeat(20) {
            idle()
            Thread.sleep(5)
        }
        assertFalse(file.exists())
    }

    @Test
    fun `R23 a graph that is let go removes the copy that is being written, with no sweep of the folder`() {
        val writing = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        val graph =
            graph(
                FileWarningStore({ file }, beforeReplace = {
                    writing.countDown()
                    goOn.await(10, TimeUnit.SECONDS)
                }),
            )
        RecordingGraph.install(graph)
        walk(graph)
        until("a write") { writing.count == 0L }
        val release =
            thread {
                Thread.sleep(200)
                goOn.countDown()
            }

        RecordingGraph.install(null)
        release.join()
        repeat(20) {
            idle()
            Thread.sleep(5)
        }

        assertFalse(file.exists())
    }

    @Test
    fun `R23 a client that is being made as its graph is let go asks nothing`() {
        var meanwhile: (() -> Unit)? = null
        val graph =
            graph(clock = {
                meanwhile?.also { meanwhile = null }?.invoke()
                NOW
            })
        RecordingGraph.install(graph)
        meanwhile = { RecordingGraph.install(null) }

        walk(graph)
        repeat(20) {
            idle()
            Thread.sleep(5)
        }

        assertTrue("$asked", asked.isEmpty())
    }

    @Test
    fun `a graph that was let go before its warnings were used makes a client that asks nothing`() {
        val graph = graph()
        RecordingGraph.install(graph)
        RecordingGraph.install(null)

        walk(graph)
        idle()

        assertTrue(asked.isEmpty())
    }

    @Test
    fun `a deleted account leaves the public warnings`() {
        val graph = graph()
        RecordingGraph.install(graph)
        kept(graph)

        AndroidLocalData(app).eraseAccountData(7)

        assertTrue(file.exists())
    }

    @Test
    fun `the device's copy is in the folder that no backup takes`() {
        kept(graph())

        assertEquals(app.noBackupFilesDir, file.parentFile)
        assertFalse(File(app.filesDir, KEPT_WARNINGS_FILE).exists())
    }

    @Test
    fun `the recording's service keeps the warnings through its walk, with no map, and stops with it`() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val graph = graph()
        RecordingGraph.install(graph)
        val controller = Robolectric.buildService(RecordingService::class.java).create()
        val service = controller.get()

        service.onStartCommand(Intent(app, RecordingService::class.java).setAction(RecordingService.ACTION_START), 0, 1)
        until("the walk's copy") { file.exists() }
        assertEquals("list", asked.first())
        assertTrue("texts/avalanche/nb" in asked)

        // Paused too: no position comes, and the client's own timer looks when the phone is awake.
        runBlocking { graph.recorder!!.pause() }
        asked.clear()
        clock.ms += EVERY_MS
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(TICK_MS))
        until("a look while paused") { "list" in asked }

        controller.destroy()
        idle()
        asked.clear()
        clock.ms += EVERY_MS
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(3 * TICK_MS))
        assertTrue(asked.isEmpty())
    }

    @Test
    fun `a followed route keeps the warnings, position by position, until Stop`() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val graph = graph()
        RecordingGraph.install(graph)
        runBlocking { cache.follow(Owners.GUEST, route()) }
        val positions = Channel<Position>(Channel.UNLIMITED)
        FollowService.positions = { flow { positions.consumeAsFlow().collect { emit(it) }.also { awaitCancellation() } } }
        val service = Robolectric.setupService(FollowService::class.java).also { followed = it }

        service.onStartCommand(Intent(app, FollowService::class.java).setAction(FollowService.ACTION_FOLLOW), 0, 1)
        until("the walk's copy") { file.exists() }

        asked.clear()
        // The clock has moved and no timer has: the position is what asks.
        clock.ms += EVERY_MS
        positions.trySend(Position(LatLon(60.0, 10.0), null, null))
        until("a look at a position") { "list" in asked }

        service.onStartCommand(Intent(app, FollowService::class.java).setAction(FollowService.ACTION_STOP), 0, 2)
        idle()
        asked.clear()
        clock.ms += EVERY_MS
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(3 * TICK_MS))
        assertTrue(asked.isEmpty())
    }

    @Test
    fun `a walk is recorded the same where the copy cannot be written`() = recordsThroughWarnings(fails = false)

    @Test
    fun `a fault of the warnings' own does not reach the walk`() = recordsThroughWarnings(fails = true)

    private fun recordsThroughWarnings(fails: Boolean) {
        val notAFolder = File(app.cacheDir, "full").apply { writeText("x") }
        val graph = graph(FileWarningStore({ File(notAFolder, KEPT_WARNINGS_FILE) }))
        throwing = fails
        // What a coroutine lets out ends the app on a phone; here it would only be printed, so it is caught and counted.
        val thread = Thread.currentThread()
        val before = thread.uncaughtExceptionHandler
        val escaped = mutableListOf<Throwable>()
        thread.setUncaughtExceptionHandler { _, error -> escaped += error }
        RecordingGraph.install(graph)
        val feed = FakeFeed()
        val scope = CoroutineScope(Dispatchers.Unconfined).also { scopes += it }
        val recorder = graph.newRecorder(feed, scope)
        walk(graph)
        until("the warnings") { "texts/avalanche/nb" in asked }

        runBlocking {
            recorder.start()
            repeat(3) {
                feed.deliver(fixAt((clock.ms - TestClock.START) / 1000, it * 100.0))
                clock.ms += EVERY_MS / 30
                graph.warnings.beat()
                idle()
            }
            recorder.idle()
        }

        thread.uncaughtExceptionHandler = before
        assertEquals(emptyList<Throwable>(), escaped)
        assertEquals(Phase.RECORDING, recorder.state.value.phase)
        assertEquals(
            3,
            runBlocking {
                stores.queue.length(
                    recorder.state.value.walk!!
                        .uuid,
                )
            },
        )
    }

    private fun route(): CachedRoute =
        CachedRoute(
            "r1",
            "Fjelltur",
            1,
            1000.0,
            null,
            null,
            ServerTrack(listOf(10.0, 10.0), listOf(60.0, 60.01), listOf(null, null), listOf(0)),
        )
}
