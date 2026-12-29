package no.turlink.app.ui.map

import android.Manifest
import android.app.Application
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import no.turlink.app.account.AccountMessage
import no.turlink.app.account.AccountUiState
import no.turlink.app.account.MARI
import no.turlink.app.follow.FollowHost
import no.turlink.app.follow.FollowState
import no.turlink.app.follow.OneWay
import no.turlink.app.map.Locate
import no.turlink.app.map.LocateMode
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.Owners
import no.turlink.app.recording.Zone
import no.turlink.app.recording.service.Position
import no.turlink.app.sync.Login
import no.turlink.app.sync.Reply
import no.turlink.app.trips.Box
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.weather.Rest
import no.turlink.app.weather.Seen
import no.turlink.app.weather.WeatherApi
import no.turlink.app.weather.WeatherCell
import no.turlink.app.weather.WeatherMemory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSensor
import java.time.Duration

/**
 * What the weather asks as the map is thrown away and made anew, after "Remove everything", a logout or a finished activity
 * (R46), told through the model alone: the rests the map would report, the position and the session.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WeatherLoadTest : MapPaneHarness() {
    private val asked = mutableListOf<WeatherCell>()
    private val models = mutableListOf<MapScreenModel>()

    private val home = LatLon(61.62, 8.28)
    private val east = LatLon(61.70, 8.50)
    private val north = LatLon(61.80, 8.70)

    /** On the way between the opening view and these. */
    private val part = LatLon(62.90, 10.10)

    /** How the first moments of a new map can come: MapLibre may or may not report the view it opened on, and when. */
    private enum class Opening { VIEW_THEN_JUMP, POSITION_BEFORE_VIEW, JUMP_ONLY }

    @After
    fun cancelOthers() = models.forEach { it.viewModelScope.cancel() }

    private fun settle() =
        repeat(30) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            Thread.sleep(2)
        }

    private fun answering() {
        weather =
            WeatherApi { cell ->
                asked += cell
                Reply(200, weatherAnswer())
            }
        model.weather.use(true)
    }

    private fun cell(at: LatLon) = WeatherCell("%.2f".format(java.util.Locale.ROOT, at.lat), "%.2f".format(java.util.Locale.ROOT, at.lon))

    private fun cells(vararg at: LatLon) = at.map(::cell)

    /** The map comes to rest on [at], zoomed in. */
    private fun rest(
        at: LatLon,
        byPerson: Boolean = false,
    ) {
        model.cameraRested(Rest(at, 14.0, Box(at.lon - 0.01, at.lat - 0.005, at.lon + 0.01, at.lat + 0.005), byPerson = byPerson))
        settle()
    }

    /**
     * The map view's part, as `MapCanvas` plays it: whose move the camera is making, and the rests it reports. A new one is a
     * map made anew.
     */
    private inner class Canvas {
        private val cause = CameraCause { model.cameraBrokeOff(it) }
        private var camera = LatLon(MapDefaults.FIRST_LAT, MapDefaults.FIRST_LON)

        /** The model's latest command starts, on its way to [to]; a followed position says where itself. */
        fun obeys(to: LatLon? = null) {
            val command = runBlocking { withTimeoutOrNull(1_000) { model.commands.first() } }
            checkNotNull(command) { "the model sent no command" }
            cause.begin(command.by, (command as? MapCommand.Follow)?.at ?: to, camera)
        }

        /** The camera gets as far as [to], without resting. */
        fun passes(to: LatLon) {
            camera = to
        }

        /** The fingers take the map. */
        fun fingers() {
            model.gesture()
            cause.fingers(camera)
        }

        /** It rests with its target on [at]; with a pane over it the place looked at is [middle]. */
        fun rests(
            at: LatLon,
            middle: LatLon? = null,
        ) {
            camera = at
            val looked = middle ?: at
            val around = Box(looked.lon - 0.01, looked.lat - 0.005, looked.lon + 0.01, looked.lat + 0.005)
            val seen = middle?.let { Seen(it, around) }
            model.cameraRested(Rest(at, 14.0, around, seen, byPerson = cause.isPersons(at)))
            settle()
        }
    }

    /** The view a map with no camera opens on: the whole of Norway. */
    private fun openingView() {
        val opensOn = LatLon(MapDefaults.FIRST_LAT, MapDefaults.FIRST_LON)
        model.cameraRested(Rest(opensOn, MapDefaults.FIRST_ZOOM, Box(-5.0, 57.0, 31.0, 71.0)))
        settle()
    }

    /** The person's own move. */
    private fun pan(to: LatLon) {
        model.gesture()
        rest(to, byPerson = true)
    }

    private fun fix(at: LatLon) = model.onPosition(Position(at, 5.0, null))

    /** A new map: the view it opens on, and the first position, which takes it to the person at [at]. */
    private fun opens(
        at: LatLon,
        how: Opening = Opening.VIEW_THEN_JUMP,
    ) {
        model.weather.use(true)
        when (how) {
            Opening.VIEW_THEN_JUMP -> {
                openingView()
                fix(at)
            }
            Opening.POSITION_BEFORE_VIEW -> {
                fix(at)
                openingView()
            }
            Opening.JUMP_ONLY -> fix(at)
        }
        rest(at)
    }

    private fun signIn() {
        login = Login("synthetic-token", Owners.account(MARI.id))
        model.sessionNow(AccountUiState.SignedIn(MARI), mapCovered = true)
        settle()
    }

    /** As the app does it: the account page covers the map, the login goes, and the model hears of it. */
    private fun logOut() {
        model.weather.use(false)
        login = null
        model.sessionNow(AccountUiState.SignedOut(), mapCovered = true)
        settle()
    }

    /** As `LocalData` and the account page do it between them. */
    private fun removeEverything(mapCovered: Boolean = true) {
        val memory = WeatherMemory.of(ApplicationProvider.getApplicationContext<Application>())
        if (mapCovered) model.weather.use(false)
        memory.erasing()
        model.sessionNow(AccountUiState.SignedOut(busy = true, message = AccountMessage.DeviceErased), mapCovered)
        runBlocking { stores.walks.zones().forEach { stores.walks.deleteZone(it.id) } }
        memory.erased(swept = true)
        model.sessionNow(AccountUiState.SignedOut(), mapCovered)
        settle()
    }

    /** A zone is added far from everything looked at here. */
    private fun addZone() = runBlocking { stores.walks.putZone(Zone(0, 60.0, 10.0, 200.0, null, 90.0, 0.4)) }

    /** The person looks around at home, so that the run has seen the map move. */
    private fun atHome() {
        answering()
        pan(east)
        pan(home)
        assertEquals(cells(east, home), asked)
        asked.clear()
    }

    /** A change of the zones while the map stands at home: home is held. */
    private fun homeHeld() {
        atHome()
        addZone()
        model.weather.zonesChanged()
        settle()
        assertEquals(cells(), asked)
    }

    private fun wipedThenOpened(how: Opening) {
        atHome()
        removeEverything()

        opens(home, how)

        assertEquals("$how asked where the map opened or jumped to", cells(), asked)
        // Two cells are quiet and a third ends it: the opening view, where it was reported, is one of them.
        pan(east)
        if (how == Opening.JUMP_ONLY) {
            assertEquals(cells(), asked)
            pan(north)
            assertEquals(cells(north), asked)
        } else {
            assertEquals(cells(east), asked)
        }
    }

    @Test
    fun `R46 after remove everything the new map asks nothing where it opens or jumps to`() = wipedThenOpened(Opening.VIEW_THEN_JUMP)

    @Test
    fun `R46 after remove everything a position that comes before the opening view is rested on changes nothing`() =
        wipedThenOpened(Opening.POSITION_BEFORE_VIEW)

    @Test
    fun `R46 after remove everything a map that never rests on its opening view asks nothing where it jumps to`() =
        wipedThenOpened(Opening.JUMP_ONLY)

    /** The activity was finished and the process lived on. */
    private fun newModel() {
        model.viewModelScope.cancel()
        models += model
        model = MapScreenModel(ApplicationProvider.getApplicationContext())
        model.weather.use(true)
    }

    @Test
    fun `R46 a new model in a living process is a new load`() {
        atHome()
        removeEverything()
        opens(home)

        newModel()
        openingView()
        // Its load has its own two quiet cells: the person's first move is within them.
        pan(east)
        assertEquals(cells(), asked)

        pan(north)
        assertEquals(cells(north), asked)
    }

    /** The map looks again where it stands, as after another screen. */
    private fun looksAgain() {
        model.weather.use(false)
        model.weather.use(true)
        settle()
    }

    /** The jump to the person at [at], after the removal, the person's own moves before it: nothing, then or afterwards. */
    private fun jumpAfterAWipeSendsNothing(at: LatLon) {
        fix(at)
        rest(at)
        assertEquals("the jump was sent", cells(), asked)

        looksAgain()
        rest(at)
        assertEquals("the next look there was sent", cells(), asked)
    }

    @Test
    fun `R46 after remove everything a jump that comes after the person's move never ends the wipe`() {
        atHome()
        removeEverything()
        model.weather.use(true)
        openingView()
        pan(east)

        jumpAfterAWipeSendsNothing(north)

        // The person's own third cell ends it by R46's rule, and then the app's cell is asked like any other.
        pan(home)
        pan(north)
        assertEquals(cells(home, north), asked)
    }

    @Test
    fun `R46 after remove everything two moves before the position leave the jump quiet`() {
        atHome()
        removeEverything()
        model.weather.use(true)
        pan(home)
        pan(east)

        jumpAfterAWipeSendsNothing(north)
    }

    @Test
    fun `R46 after remove everything under a map in front the first position is quiet`() {
        atHome()
        newModel()
        openingView()
        removeEverything(mapCovered = false)
        model.weather.use(true)
        pan(east)

        jumpAfterAWipeSendsNothing(north)
    }

    @Test
    fun `R46 after remove everything a new model's jump after a move is quiet`() {
        atHome()
        removeEverything()
        newModel()
        openingView()
        pan(east)

        jumpAfterAWipeSendsNothing(north)
    }

    /** What the phone stores as held. */
    private fun held() =
        ApplicationProvider
            .getApplicationContext<Application>()
            .getSharedPreferences("turlink_weather", Context.MODE_PRIVATE)
            .getString("held", null)

    /**
     * Cells held, a logout, and a jump to a cell that is not held, with [touched] happening between the position and the map's
     * rest: nothing is sent, the hold stands, and the map has not been seen to move.
     */
    private fun jumpStaysTheApps(touched: Canvas.() -> Unit) {
        val canvas = Canvas()
        openingView()
        fix(east)
        canvas.obeys()
        canvas.touched()
        canvas.rests(east)

        assertEquals("the jump was sent", cells(), asked)
        assertEquals("the hold was released", "6162,828;6162,828", held())
        // Not seen to move: removed with the map standing, two cells are quiet still.
        removeEverything(mapCovered = false)
        pan(north)
        assertEquals("the jump counted as a move", cells(), asked)
    }

    private fun heldAndLoggedOut() {
        signIn()
        homeHeld()
        logOut()
        model.weather.use(true)
    }

    /** Near [home], in its cell. */
    private val byHome = LatLon(61.621, 8.28)

    /**
     * Cells held away from [home], Locate pressed [presses] times (once follows, twice turns the map with the person), and a
     * logout under the account page, which leaves that mode on. The next position is a first one.
     */
    private fun followingOverALogout(presses: Int): Canvas {
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context.getSystemService(SensorManager::class.java)).addSensor(ShadowSensor.newInstance(Sensor.TYPE_ROTATION_VECTOR))
        shadowOf(context).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        signIn()
        answering()
        pan(north)
        addZone()
        model.weather.zonesChanged()
        settle()
        asked.clear()
        repeat(presses) { model.locate() }
        logOut()
        model.weather.use(true)
        return Canvas()
    }

    private fun assertNothingSaid() {
        assertEquals("sent", cells(), asked)
        assertEquals("6180,870;6180,870", held())
        assertFalse("counted as a move", memory().hasMoved)
    }

    private fun nextFollow() = runBlocking { withTimeoutOrNull(1_000) { model.commands.first() } } as MapCommand.Follow

    @Test
    fun `R46 a compass reading before the first jump has run leaves it the app's`() {
        val canvas = followingOverALogout(presses = 2)
        assertEquals(LocateMode.FACING, model.ui.value.locate)
        openingView()
        fix(home)
        model.onHeading(90.0)
        canvas.obeys()

        canvas.rests(home)

        assertNothingSaid()
    }

    @Test
    fun `R46 a compass reading that takes the first jump over leaves it the app's`() {
        val canvas = followingOverALogout(presses = 2)
        openingView()
        fix(home)
        canvas.obeys()
        model.onHeading(90.0)
        canvas.obeys()

        canvas.rests(home)

        assertNothingSaid()
    }

    @Test
    fun `R46 a second fix before the first jump has landed leaves it the app's`() {
        val canvas = followingOverALogout(presses = 1)
        fix(home)
        // The opening view is reported only now: a rest, but not the jump's.
        openingView()
        canvas.obeys()
        fix(byHome)
        canvas.obeys()

        canvas.rests(byHome)

        assertNothingSaid()
    }

    /** What follows is the person's: the rest at home asks about it. */
    private fun assertTheirs(canvas: Canvas) {
        canvas.obeys()
        canvas.rests(home)
        assertEquals(cells(home), asked)
    }

    @Test
    fun `R46 a finger ends the first jump's claim on what follows`() {
        val canvas = followingOverALogout(presses = 1)
        openingView()
        fix(home)
        canvas.obeys()

        canvas.fingers()
        // Record: the map follows again.
        model.zoneOfferSkip()
        fix(byHome)

        assertTheirs(canvas)
    }

    @Test
    fun `R46 Locate ends the first jump's claim on what follows`() {
        val canvas = followingOverALogout(presses = 0)
        openingView()
        fix(home)
        canvas.obeys()

        model.locate()

        assertTheirs(canvas)
    }

    @Test
    fun `R46 a framing the person chooses ends the first jump's claim on what follows`() {
        val canvas = followingOverALogout(presses = 1)
        openingView()
        fix(home)
        canvas.obeys()

        model.fitTo(listOf(north), own = false)
        canvas.obeys(north)
        model.zoneOfferSkip()
        fix(byHome)

        assertTheirs(canvas)
    }

    @Test
    fun `R46 a position in another cell ends the first jump's claim, also back in its own`() {
        // Not following when it comes, so that no move of the map says so.
        val canvas = followingOverALogout(presses = 0)
        openingView()
        fix(home)
        canvas.obeys()

        fix(east)
        model.zoneOfferSkip()
        fix(home)

        assertTheirs(canvas)
    }

    @Test
    fun `R46 once the first jump has landed, a fix and a compass turn are the person's`() {
        val canvas = followingOverALogout(presses = 2)
        openingView()
        fix(home)
        canvas.obeys()
        canvas.rests(home)

        fix(byHome)
        assertFalse("the fix", nextFollow().own)
        model.onHeading(90.0)
        assertFalse("the turn", nextFollow().own)
    }

    @Test
    fun `R46 a compass turn takes over a followed move, and is the person's only once it has arrived`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context.getSystemService(SensorManager::class.java)).addSensor(ShadowSensor.newInstance(Sensor.TYPE_ROTATION_VECTOR))
        signIn()
        homeHeld()
        // The map turns with the person, and goes on doing so over the logout.
        model.locate()
        model.locate()
        assertEquals(LocateMode.FACING, model.ui.value.locate)
        logOut()
        model.weather.use(true)
        val canvas = Canvas()
        openingView()
        fix(home)
        canvas.obeys()
        canvas.rests(home)
        fix(east)
        model.onHeading(90.0)
        canvas.obeys()

        canvas.passes(part)
        canvas.rests(part)
        assertEquals("sent part-way", cells(), asked)
        assertEquals("6162,828;6162,828", held())

        // Following is what the person asked for: the compass turns the map about where they are.
        canvas.rests(east)
        assertEquals(cells(east), asked)
    }

    @Test
    fun `R46 a zoom button during the jump is no move`() {
        heldAndLoggedOut()

        jumpStaysTheApps {
            model.zoom(true)
            obeys()
        }
    }

    @Test
    fun `R46 a finger on the map before the jump runs is no move`() {
        heldAndLoggedOut()

        jumpStaysTheApps { model.gesture() }
    }

    /** Why nothing may be asked about a place the person did not take the map to. */
    private enum class Silence { HELD, QUIET }

    private fun memory() = WeatherMemory.of(ApplicationProvider.getApplicationContext<Application>())

    private fun wiped() =
        ApplicationProvider
            .getApplicationContext<Application>()
            .getSharedPreferences("turlink_weather", Context.MODE_PRIVATE)
            .getBoolean("wiped", false)

    /** A new load with cells held, or with a removal's quiet, and no move seen in it. */
    private fun silenced(why: Silence) {
        if (why == Silence.HELD) {
            homeHeld()
        } else {
            atHome()
            removeEverything()
        }
        newModel()
        settle()
        asked.clear()
    }

    /** Nothing was sent, the hold or the quiet stands, and the map has not been seen to move. */
    private fun assertSilent(why: Silence) {
        assertEquals("$why: sent", cells(), asked)
        if (why == Silence.HELD) assertEquals("$why", "6162,828;6162,828", held()) else assertTrue("$why: ended", wiped())
        assertFalse("$why: counted as a move", memory().hasMoved)
    }

    private fun restsPartWayThenLooksAgain(why: Silence) {
        silenced(why)
        val canvas = Canvas()
        openingView()
        fix(east)
        canvas.obeys()
        canvas.passes(part)
        // A finger down stops the glide: the camera rests where it was, with nothing dragged.
        canvas.rests(part)

        looksAgain()
        model.weather.zonesChanged()
        settle()

        assertSilent(why)
    }

    @Test
    fun `R46 a jump broken off part-way is no move, at the next look neither, with cells held`() = restsPartWayThenLooksAgain(Silence.HELD)

    @Test
    fun `R46 a jump broken off part-way is no move, at the next look neither, after a removal`() = restsPartWayThenLooksAgain(Silence.QUIET)

    private fun caughtByADrag(why: Silence) {
        silenced(why)
        val canvas = Canvas()
        openingView()
        fix(east)
        canvas.obeys()
        canvas.passes(part)
        // No rest comes between: the drag begins at once and ends in the same cell.
        canvas.fingers()
        canvas.rests(LatLon(part.lat + 0.001, part.lon))

        assertSilent(why)
    }

    @Test
    fun `R46 a jump caught by a short drag stays the app's where it was caught, with cells held`() = caughtByADrag(Silence.HELD)

    @Test
    fun `R46 a jump caught by a short drag stays the app's where it was caught, after a removal`() = caughtByADrag(Silence.QUIET)

    private fun madeAnewMidGlide(why: Silence) {
        silenced(why)
        var canvas = Canvas()
        openingView()
        fix(east)
        canvas.obeys()
        canvas.passes(part)
        // The activity is made anew: the new map starts where the camera was, and is told of the move again.
        model.cameraMoved(CameraInfo(part, 14.0, 5.0))
        model.mapOpened()
        canvas = Canvas()
        canvas.passes(part)
        canvas.rests(part)
        canvas.obeys()
        canvas.rests(east)

        assertSilent(why)
    }

    @Test
    fun `R46 a map made anew in the middle of the jump moves nothing, with cells held`() = madeAnewMidGlide(Silence.HELD)

    @Test
    fun `R46 a map made anew in the middle of the jump moves nothing, after a removal`() = madeAnewMidGlide(Silence.QUIET)

    @Test
    fun `R46 a command of the person's that a new map is told again is still theirs`() {
        silenced(Silence.HELD)
        openingView()
        pan(home)
        var canvas = Canvas()
        canvas.passes(home)
        model.fitTo(listOf(north), own = false)
        canvas.obeys(north)
        canvas.passes(part)
        model.cameraMoved(CameraInfo(part, 14.0, 5.0))
        model.mapOpened()
        canvas = Canvas()
        canvas.passes(part)
        canvas.rests(part)
        assertEquals("sent part-way", cells(), asked)

        canvas.obeys(north)
        canvas.rests(north)

        assertEquals(cells(north), asked)
    }

    /** The person stands on a cell of their own, which is not held, while cells are. */
    private fun standsOnEast() {
        silenced(Silence.HELD)
        opens(part)
        pan(east)
        assertEquals(cells(east), asked)
    }

    /** Away from it and back: it is asked about again, so it has not become the app's. */
    private fun assertStillTheirs() {
        pan(north)
        pan(east)
        assertEquals(cells(east, north, east), asked)
    }

    @Test
    fun `R46 an unmoved rest does not take the cell the person stands on from them`() {
        standsOnEast()

        rest(east)

        assertStillTheirs()
    }

    @Test
    fun `R46 a jump caught before it left does not take the cell the person stands on from them`() {
        standsOnEast()
        val canvas = Canvas()
        canvas.passes(east)
        model.fitTo(listOf(north), own = true)
        canvas.obeys(north)

        // The camera has not left the cell yet.
        canvas.fingers()

        assertStillTheirs()
    }

    @Test
    fun `R46 the first jump is the app's also where the map already follows`() {
        silenced(Silence.HELD)
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        model.zoneOfferSkip()
        assertTrue("the map does not follow", Locate.following(model.ui.value.locate))
        val canvas = Canvas()
        openingView()

        fix(east)
        canvas.obeys()
        canvas.rests(east)

        assertSilent(Silence.HELD)
    }

    private fun finderOverAnUnmovedMap(why: Silence) {
        silenced(why)
        val canvas = Canvas()
        openingView()
        fix(east)
        canvas.obeys()
        canvas.rests(east)
        // The fingers were the last to move the camera, and it has not moved since.
        canvas.fingers()

        canvas.rests(east, middle = part)

        assertSilent(why)
    }

    @Test
    fun `R46 a finder newly over an unmoved map is no move, with cells held`() = finderOverAnUnmovedMap(Silence.HELD)

    @Test
    fun `R46 a finder newly over an unmoved map is no move, after a removal`() = finderOverAnUnmovedMap(Silence.QUIET)

    @Test
    fun `R46 a finder newly over an unmoved map looks at no new cell`() {
        atHome()
        asked.clear()

        rest(home, byPerson = true)
        restUnderAPane(target = home, middle = part)

        assertEquals(cells(), asked)
    }

    @Test
    fun `R46 removing everything under a map in front, an unmoved rest with its middle shifted says nothing`() {
        atHome()
        newModel()
        val canvas = Canvas()
        // The person's own cell, so that nothing but the unmoved camera makes the next rest the app's.
        canvas.fingers()
        canvas.rests(home)
        asked.clear()

        removeEverything(mapCovered = false)
        model.weather.use(true)
        canvas.rests(home, middle = part)

        assertSilent(Silence.QUIET)
    }

    @Test
    fun `R46 a short drag under a pane is quiet by where the camera was caught, with cells held`() {
        silenced(Silence.HELD)
        val canvas = Canvas()
        openingView()
        fix(east)
        canvas.obeys()
        canvas.passes(part)
        canvas.fingers()

        // The camera is still in that cell, and the place looked at beside the pane is in another.
        canvas.rests(LatLon(part.lat + 0.001, part.lon), middle = north)

        assertSilent(Silence.HELD)
    }

    /** The person on a held cell of a new load, where the app's jump took the map. */
    private fun onHeldHome(): Canvas {
        silenced(Silence.HELD)
        val canvas = Canvas()
        openingView()
        fix(home)
        canvas.obeys()
        canvas.rests(home)
        assertSilent(Silence.HELD)
        return canvas
    }

    private fun assertReleasedAndAsked(at: LatLon) {
        assertEquals(cells(at), asked)
        assertNull("the hold stands", held())
        assertTrue(memory().hasMoved)
    }

    @Test
    fun `R46 a pan off a held cell releases it`() {
        val canvas = onHeldHome()

        canvas.fingers()
        canvas.rests(east)

        assertReleasedAndAsked(east)
    }

    @Test
    fun `R46 Locate that has arrived off a held cell releases it`() {
        val canvas = onHeldHome()
        fix(east)

        model.locate()
        canvas.obeys()
        canvas.passes(part)
        canvas.rests(east)

        assertReleasedAndAsked(east)
    }

    @Test
    fun `R46 a framing the person chose that has arrived off a held cell releases it`() {
        val canvas = onHeldHome()

        model.fitTo(listOf(north), own = false)
        canvas.obeys(north)
        canvas.rests(north)

        assertReleasedAndAsked(north)
    }

    @Test
    fun `R46 the view the map opens on releases nothing`() {
        signIn()
        homeHeld()
        logOut()
        model.weather.use(true)
        pan(home)

        openingView()
        pan(home)
        assertEquals(cells(), asked)

        // A new model's map opens on the same view.
        newModel()
        pan(home)
        openingView()
        pan(home)
        assertEquals(cells(), asked)
    }

    @Test
    fun `R46 where the app went on an earlier load is a cell like any other on the next`() {
        heldAndLoggedOut()
        opens(east)

        newModel()
        openingView()
        pan(north)
        pan(east)

        assertEquals(cells(north, east), asked)
    }

    private fun heldThenLoggedOut(how: Opening) {
        signIn()
        homeHeld()
        logOut()

        opens(home, how)

        assertEquals("$how asked for the held cell", cells(), asked)
        // The control: the person's own move from it is asked about.
        pan(east)
        assertEquals(cells(east), asked)
    }

    @Test
    fun `R46 after a logout the jump to a held cell sends nothing`() = heldThenLoggedOut(Opening.VIEW_THEN_JUMP)

    @Test
    fun `R46 after a logout a position before the opening view releases nothing`() = heldThenLoggedOut(Opening.POSITION_BEFORE_VIEW)

    @Test
    fun `R46 after a logout a jump with no opening view sends nothing`() = heldThenLoggedOut(Opening.JUMP_ONLY)

    @Test
    fun `R46 while cells are held the cell a new map jumps to is quiet, and asked once the person's moves have ended the hold`() {
        signIn()
        homeHeld()
        logOut()

        // Not one of the held cells: it is where the app went itself.
        opens(east)
        assertEquals(cells(), asked)

        pan(north)
        assertEquals(cells(north), asked)

        // The hold stands until the person moves off a held cell, and the app's own cell is quiet as long.
        pan(east)
        pan(home)
        pan(east)
        assertEquals(cells(north), asked)
        // Off the held cell to a cell of their own: from there on the app's cell is one like any other.
        val west = LatLon(61.62, 7.90)
        pan(home)
        pan(west)
        pan(east)
        assertEquals(cells(north, west, east), asked)
    }

    /** The map rests with its target on [target] and a pane over its foot, so that the place looked at is [middle]. */
    private fun restUnderAPane(
        target: LatLon,
        middle: LatLon,
    ) {
        val around = Box(middle.lon - 0.01, middle.lat - 0.005, middle.lon + 0.01, middle.lat + 0.005)
        model.cameraRested(Rest(target, 14.0, around, Seen(middle, around)))
        settle()
    }

    @Test
    fun `R46 the jump is the app's own where a pane moves the middle that is looked at`() {
        heldAndLoggedOut()
        val middle = LatLon(east.lat + 0.01, east.lon)
        openingView()
        fix(east)
        restUnderAPane(target = east, middle = middle)
        assertEquals(cells(), asked)

        // What the app showed there is the app's too: quiet while the hold stands, also with no pane over it.
        pan(north)
        asked.clear()
        pan(middle)
        assertEquals(cells(), asked)
    }

    @Test
    fun `R46 the jump does not release a hold that was taken on the view the map opened on`() {
        signIn()
        atHome()
        // Added while no weather looked, so the next map's opening view is the first to see it.
        model.weather.use(false)
        addZone()
        logOut()

        opens(east)
        assertEquals("the jump released the hold", cells(), asked)

        pan(north)
        assertEquals(cells(north), asked)
    }

    @Test
    fun `R46 a map that has only jumped has not been seen to move`() {
        answering()
        opens(home)
        asked.clear()

        // Removed with the map standing where it was: two cells are quiet still.
        removeEverything(mapCovered = false)
        pan(east)
        assertEquals(cells(), asked)

        pan(north)
        assertEquals(cells(north), asked)
    }

    @Test
    fun `R46 the jump is the app's own though the person moved before the position came`() {
        signIn()
        homeHeld()
        logOut()
        model.weather.use(true)
        openingView()
        pan(east)
        assertEquals(cells(east), asked)

        fix(north)
        rest(north)

        assertEquals(cells(east), asked)
    }

    @Test
    fun `R46 the route the app frames on a new map is where the map starts`() {
        signIn()
        homeHeld()
        logOut()
        val line = listOf(LonLatPoint(north.lon, north.lat), LonLatPoint(north.lon + 0.02, north.lat + 0.01))
        FollowHost.set(FollowState("t1", "Tur", listOf(line), OneWay(100.0)))
        try {
            model.weather.use(true)
            val canvas = Canvas()
            openingView()
            model.mapOpened()
            // As the map does, which works out where the framing goes.
            canvas.obeys(north)
            canvas.rests(north)

            assertEquals(cells(), asked)
        } finally {
            FollowHost.clear()
        }
    }

    @Test
    fun `R46 a walker followed out of a held cell releases it, and not by walking within it`() {
        silenced(Silence.HELD)
        // Record: the walk follows, and the person who started it asked for that.
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        model.zoneOfferSkip()
        assertTrue("the walk does not follow", Locate.following(model.ui.value.locate))
        val canvas = Canvas()
        openingView()
        fix(home)
        canvas.obeys()
        canvas.rests(home)

        val step = LatLon(home.lat + 0.001, home.lon)
        fix(step)
        canvas.obeys()
        canvas.rests(step)
        assertSilent(Silence.HELD)

        fix(east)
        canvas.obeys()
        canvas.rests(east)
        assertReleasedAndAsked(east)
    }

    @Test
    fun `R46 a logout takes back a request that waits to leave`() {
        signIn()
        answering()
        model.cameraRested(Rest(home, 14.0, Box(8.27, 61.615, 8.29, 61.625)))
        shadowOf(Looper.getMainLooper()).idle()

        // The model hears of it before the screen has put the weather out of use.
        login = null
        model.sessionNow(AccountUiState.SignedOut(), mapCovered = true)
        settle()

        assertEquals(cells(), asked)
    }

    private fun erasedWhileARequestWaits(mapCovered: Boolean) {
        answering()
        model.cameraRested(Rest(home, 14.0, Box(8.27, 61.615, 8.29, 61.625)))
        shadowOf(Looper.getMainLooper()).idle()

        model.sessionNow(AccountUiState.SignedOut(busy = true, message = AccountMessage.DeviceErased), mapCovered)
        settle()

        assertEquals(cells(), asked)
        assertNull(model.weather.shown.value)
    }

    @Test
    fun `R46 remove everything takes back a request that waits to leave`() = erasedWhileARequestWaits(mapCovered = true)

    @Test
    fun `R46 remove everything takes it back under a map in front too`() = erasedWhileARequestWaits(mapCovered = false)

    @Test
    fun `R46 remove everything keeps no answer under a map that stays in front`() {
        atHome()

        removeEverything(mapCovered = false)
        model.weather.use(false)
        model.weather.use(true)
        rest(home)

        assertNull("the answer from before the removal is shown", model.weather.shown.value)
        assertEquals(cells(), asked)
    }

    @Test
    fun `R46 a request that has left is taken back when the map goes out of use`() {
        val answer = CompletableDeferred<Unit>()
        weather =
            WeatherApi { cell ->
                asked += cell
                answer.await()
                Reply(200, weatherAnswer())
            }
        model.weather.use(true)
        rest(home)
        assertEquals(cells(home), asked)

        model.weather.use(false)
        answer.complete(Unit)
        settle()

        assertNull(model.weather.shown.value)
    }

    @Test
    fun `R46 a logout takes the answer about the one before off the screen, and it is asked anew`() {
        signIn()
        atHome()
        assertNotNull(model.weather.shown.value)

        logOut()
        assertNull("the one before's place is still shown", model.weather.shown.value)

        model.weather.use(true)
        pan(home)
        assertEquals("an answer was kept", cells(home), asked)
    }

    @Test
    fun `R46 a look that could not read the zones is made again at the next rest`() {
        answering()
        openingView()
        zonesUnreadable = true
        rest(home)
        assertEquals(cells(), asked)
        assertNull(model.weather.shown.value)

        zonesUnreadable = false
        // The same cell, at the next stop.
        rest(LatLon(home.lat + 0.001, home.lon))

        assertEquals(cells(home), asked)
    }

    /** The trimmer opens and stays opening: signed out, or without the trip, it closes by itself, and at times before the next line. */
    private fun openTrimmer() {
        login = Login("synthetic-token", Owners.account(MARI.id))
        server.beforeTrimTrack = { awaitCancellation() }
        model.trim("a-made-up-trip")
    }

    @Test
    fun `R46 a rest under the trimmer is nobody's look`() {
        answering()
        rest(home)
        openTrimmer()

        model.cameraRested(Rest(east, 14.0, Box(8.49, 61.695, 8.51, 61.705)))
        settle()

        assertEquals(cells(home), asked)
    }

    @Test
    fun `R46 a zoom after the trimmer moved the map looks where it looked`() {
        answering()
        val view = Box(8.0, 61.5, 8.6, 61.8)
        model.cameraRested(Rest(home, 12.0, view))
        settle()
        openTrimmer()
        // The map moves to keep the handle in view; home is still on the screen.
        val carried = LatLon(61.66, 8.40)
        model.cameraRested(Rest(carried, 12.0, view))
        model.trimmer.close()
        settle()

        // A zoom about the middle.
        model.cameraRested(Rest(carried, 13.0, view))
        settle()

        assertEquals(cells(home), asked)
    }

    @Test
    fun `R46 the move under the trimmer is nobody's look, though the trimmer closes before it lands`() {
        answering()
        val view = Box(8.0, 61.5, 8.6, 61.8)
        model.cameraRested(Rest(home, 12.0, view))
        settle()
        openTrimmer()
        val carried = LatLon(61.66, 8.40)
        // As the map does when it starts to move for the handle.
        model.cameraCarries(carried)
        model.trimmer.close()

        model.cameraRested(Rest(carried, 12.0, view))
        settle()
        model.cameraRested(Rest(carried, 13.0, view))
        settle()
        assertEquals(cells(home), asked)
        // The move landed once: a zoom there afterwards is the person's, and too far out leaves no weather.
        model.cameraRested(Rest(carried, 7.0, view))
        settle()
        assertNull(model.weather.shown.value)

        // A finger that stops such a move on its way has looked where it stopped it, and where it was headed is free again.
        model.cameraCarries(north)
        rest(east)
        rest(north)
        assertEquals(cells(home, east, north), asked)
    }
}
