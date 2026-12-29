package no.turlink.app.ui.map

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.MotionDurationScale
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.android.awaitFrame
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import no.turlink.app.radar.Part
import no.turlink.app.radar.RadarClient
import no.turlink.app.radar.RadarFacts
import no.turlink.app.radar.RadarFilm
import no.turlink.app.radar.RadarGrid
import no.turlink.app.radar.RadarNote
import no.turlink.app.radar.RadarPicture
import no.turlink.app.radar.RadarPlayer
import no.turlink.app.radar.RadarPlaying
import no.turlink.app.radar.RadarSeen
import no.turlink.app.radar.RadarShown
import no.turlink.app.radar.RadarState
import no.turlink.app.radar.RadarTime
import no.turlink.app.radar.outIn
import no.turlink.app.radar.radarNotes
import no.turlink.app.radar.withNear
import no.turlink.app.recording.RadarMode
import no.turlink.app.trips.Box
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.ui.theme.Motion
import no.turlink.app.weather.Rest
import java.io.IOException
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.roundToInt

/** Where the radar's image is drawn: a style of the map ([RadarLayer]). */
interface RadarSurface {
    /** Draws [image] over [box], and eases it in over [fadeMs] where nothing was. It is copied before this returns. */
    fun show(
        image: Bitmap,
        box: Box,
        fadeMs: Long,
    )

    /** Lets it fade over [fadeMs]; [rest] is to be called once it has. */
    fun hide(fadeMs: Long)

    /** What has faded is taken off. */
    fun rest()
}

/** The hour as the strip's handle has it, but for where the handle is ([MapRadar.at]). */
data class RadarHour(
    val from: Long,
    val to: Long,
    /** The time that is said of the handle: that of the picture there is most of. */
    val says: Long,
    val playing: Boolean,
)

/** What the strip shows. */
data class RadarStripShown(
    val notes: List<RadarNote>,
    /** When the picture on the map is from; null with none there. */
    val time: Long?,
    val minutesAgo: Int,
    /** Null with one picture alone, or none. */
    val hour: RadarHour?,
    /** The map is too close to see the rain around. */
    val close: Boolean,
    /** It lies on photographs, whose dark ground the key's colours are shown on. */
    val photo: Boolean,
)

/**
 * The map screen's hold on the precipitation radar (map-screen R54): a port of `RadarOnMap.vue`. It asks our server through the
 * [RadarClient], draws the pictures of the last hour on the map ([RadarFilm], [RadarSurface]) and says what the strip has to say of
 * them. Switched on, the newest shows at once, the hour plays through once when all of it is here, and it rests on the newest again.
 *
 * It is never a silent blank: what is fetched, old or not to be had is said, and so is a radar that is out and would have seen some
 * of the map, and a middle that no radar sees. **The time is the drawn picture's**, whatever is wanted and on its way.
 *
 * Requests are the same for every place. Only the person's mode is remembered. An open radar returns on the newest picture,
 * paused. A hidden one returns as a shortcut without fetching anything. Everything is called on the main thread.
 */
class MapRadar(
    private val scope: CoroutineScope,
    client: RadarClient,
    initial: RadarMode = RadarMode.OFF,
    private val remember: (RadarMode) -> Unit = {},
    /** Whether the phone saves mobile data: then only the newest picture is fetched until somebody asks for the hour. */
    private val saving: () -> Boolean = { false },
    /** Said in passing: the layer was on, and the site has no radar. */
    private val unavailable: () -> Unit = {},
    /** A clock that never jumps and counts sleep. */
    private val elapsed: () -> Long = SystemClock::elapsedRealtime,
    private val working: CoroutineDispatcher = Dispatchers.Default,
    frame: suspend () -> Long = { awaitFrame() },
) {
    /** The client of the graph in force: the graph is made again after "Remove everything". */
    private var client = client
    private var following: Job? = null

    private var mode by mutableStateOf(initial)

    /** The two switches follow the precipitation, which goes away with the controls. */
    val on: Boolean get() = mode == RadarMode.OPEN

    /** The cloud stays when the person hides the radar, until they turn it off. */
    val shortcut: Boolean get() = mode != RadarMode.OFF && !away

    /** Whether the forecast offers the switch: where there is something to see, and once there until the forecast closes. */
    var offered by mutableStateOf(false)
        private set

    /** Where the handle is, as a time. It moves with every frame while the hour plays: read it where it is drawn. */
    var at by mutableLongStateOf(0L)
        private set
    private var shown by mutableStateOf(RadarShown())

    /** The time, for what has an age: anew every twenty seconds, and whenever something happens. */
    private var now by mutableLongStateOf(client.clock())
    private var view by mutableStateOf<Rest?>(null)
    private var satellite by mutableStateOf(false)
    private var offline by mutableStateOf(false)

    /** Something else has the map: a review, or a zone that is placed. */
    private var away by mutableStateOf(false)

    /** The picture on the map. */
    private var drawn by mutableStateOf<RadarTime?>(null)
    private var hour by mutableStateOf<RadarHour?>(null)
    private var fetching by mutableStateOf(false)
    private var lost by mutableStateOf(false)
    private var slow by mutableStateOf(false)

    /**
     * What the newest picture says of what the map shows, and which that is. When the map has come to rest elsewhere it is of the last
     * place for the moment the reading takes, as it is while the map moves: what is said would else come and go with every small move.
     */
    private var seen by mutableStateOf<Pair<RadarTime, RadarSeen>?>(null)

    /** Where the pictures lie; known with the first of them. */
    private var grid by mutableStateOf<RadarGrid?>(null)

    /** Whether the site has the radar, as far as is known: the layers panel's group and the forecast's switch are there. */
    val offers: Boolean get() = on || !shown.off

    /** Whether the radar is on the map, for whose picture is owed a credit. */
    val showing: Boolean get() = on && !away

    private var covered = false
    private var front = false
    private var left: Long? = null

    /** The forecast is open. */
    private var forecast = false

    /** It is open, and may be asked for. */
    private var asked = false

    /** The phone has its animations removed. */
    private var still: () -> Boolean = { false }
    private var surface: RadarSurface? = null

    /** The map's own fades do not ask the phone themselves. */
    private val fadeMs get() = if (still()) 0L else Motion.PANE_MS.toLong()

    /** The hour is to be played through once, when all of it is here and there is something to see of it. */
    private var once = false

    /** The player has been given the pictures of this list. */
    private var listed: List<RadarTime>? = null

    /** What was looked at last: which picture, and where the map was. */
    private var looked: Pair<String, Rest>? = null
    private var looking: Job? = null
    private var ticking: Job? = null
    private var waiting: Job? = null
    private var fading: Job? = null

    /** The part that was drawn last, and what it covers. */
    private var over: Pair<Part, Box>? = null

    private val film =
        RadarFilm(
            scope = scope,
            source = { this.client.picture(it) },
            draw = ::draw,
            working = working,
        )
    private val player =
        RadarPlayer(
            scope = scope,
            film = film,
            frame = frame,
            still = { still() },
            tell = ::tell,
            lost = {
                lost = true
                changed()
            },
        )

    init {
        follow()
    }

    private val state: RadarState?
        get() = shown.list?.stateAt(now) ?: RadarState.UNAVAILABLE.takeIf { shown.failed }

    /** The newest picture that may be shown. */
    private val newest: RadarTime?
        get() = if (state == RadarState.UNAVAILABLE) null else shown.list?.newest

    /** The map shows nothing of what the pictures cover, so none will be drawn. */
    private val outside: Boolean
        get() = view?.let { grid?.part(it.view) == null && grid != null } == true

    /** Too close to see the rain around, by where the map came to rest. */
    private val close: Boolean get() = (view?.zoom ?: 0.0) > CLOSE

    private val wanted get() = showing || (asked && !away)

    /** What the strip shows; null while it is off the map. */
    val strip: RadarStripShown? by derivedStateOf {
        if (!showing) {
            null
        } else {
            val time = drawn
            RadarStripShown(
                notes = notes(),
                time = time?.at,
                minutesAgo = time?.let { max(1, ((now - it.at) / MINUTE_MS.toDouble()).roundToInt()) } ?: 1,
                hour = hour.takeIf { time != null },
                close = close,
                photo = satellite,
            )
        }
    }

    private fun notes(): List<RadarNote> {
        val last = newest
        val box = view?.view
        return radarNotes(
            RadarFacts(
                state = state,
                newest = last.takeIf { box != null },
                offline = offline,
                slow = slow,
                lost = lost,
                out = if (box == null) emptyList() else outIn(shown.list?.out.orEmpty(), box).map { it.name },
                seen = seen?.takeIf { it.first.url == last?.url }?.second,
                resting = drawn?.url == last?.url && hour?.playing != true,
            ),
        )
    }

    // ----------------------------------------------------------------------------------------------------------------
    // What the person does

    /** The switch in the layers panel or the forecast. */
    fun switch() = put(if (on) RadarMode.OFF else RadarMode.OPEN)

    /** The crossed-out eye and the cloud hide the radar or bring it back at rest. */
    fun toggleVisibility() {
        if (shortcut) put(if (on) RadarMode.HIDDEN else RadarMode.OPEN)
    }

    /** The strip's power button also removes the cloud. */
    fun turnOff() = put(RadarMode.OFF)

    private fun put(next: RadarMode) {
        if (mode == next || (next != RadarMode.OFF && !offers)) return
        once = mode == RadarMode.OFF && next == RadarMode.OPEN && !still() && !saving()
        mode = next
        remember(next)
        lost = false
        changed()
    }

    /** Play and Pause. */
    fun toggle() {
        if (covered || !showing || !front) return
        once = false
        lost = false
        if (hour?.playing == true) player.pause() else player.play()
        changed()
    }

    /** The handle was moved to [time]. */
    fun pick(time: Long) {
        if (covered || !showing || !front) return
        once = false
        lost = false
        player.pick(time)
        changed()
    }

    /** The forecast opened or closed. With Data Saver on nothing is fetched to find out whether there is something to see. */
    fun forecast(open: Boolean) {
        val saves = saving()
        // Told again by a screen that is made anew (a turned phone) it stays, and so it does while the forecast is on its way out.
        if (open && !forecast) offered = mode != RadarMode.OFF || saves
        forecast = open
        asked = open && !offered && !saves
        changed()
    }

    // ----------------------------------------------------------------------------------------------------------------
    // What the screen tells

    /** A sheet borrows the controls' space. Keep the latest picture, but never play without a Pause button. */
    fun covered(covered: Boolean) {
        if (this.covered == covered) return
        this.covered = covered
        if (covered && hour != null) player.rest()
        changed()
    }

    /** Whether the map is in front. After an hour away the server may have enabled the radar again. */
    fun use(inFront: Boolean) {
        if (inFront == front) return
        front = inFront
        if (inFront) {
            val since = left
            if (since != null && elapsed() - since >= AWAY_MS) client.retry()
        } else {
            left = elapsed()
            once = false
            // Nobody looks: it does not play on, and there is a newer picture when somebody does again.
            if (hour != null) player.rest()
        }
        client.use(inFront)
        changed()
    }

    /** Something else has the map. The radar comes back afterwards, without playing. */
    fun away(away: Boolean) {
        if (away == this.away) return
        this.away = away
        if (away) once = false
        changed()
    }

    /** The camera has come to rest. */
    fun rested(rest: Rest) {
        view = rest
        changed()
    }

    /** The map moves: what it shows ([box]) may leave the part that is cut before it comes to rest. */
    fun moved(box: () -> Box) {
        if (drawn != null) aim(box())
    }

    /** Which base map it lies on. */
    fun base(satellite: Boolean) {
        this.satellite = satellite
    }

    /** Asked at each step, since the phone's setting can change meanwhile. */
    fun motion(still: () -> Boolean) {
        this.still = still
    }

    /** A style of the map to draw on. */
    fun attach(surface: RadarSurface) {
        this.surface = surface
        film.again()
    }

    fun detach(surface: RadarSurface) {
        if (this.surface === surface) this.surface = null
    }

    /** The graph is erased: nothing is held, and nothing is asked. [bind] follows with the new one's. */
    fun drop() {
        // The preference file is being erased. Writing an off choice here could recreate it.
        mode = RadarMode.OFF
        once = false
        offered = false
        forecast = false
        asked = false
        lost = false
        client.want(false)
        client.use(false)
        shown = RadarShown()
        changed()
    }

    /** The graph of now, after it was made again. */
    fun bind(client: RadarClient) {
        if (client === this.client) return
        drop()
        this.client = client
        grid = null
        follow()
        client.use(front)
        changed()
    }

    private fun follow() {
        following?.cancel()
        following =
            scope.launch {
                launch {
                    client.online.collect {
                        offline = !it
                        // What was asked for without a network can be asked for again.
                        if (it) lost = false
                        changed()
                    }
                }
                client.shown.collect { heard(it) }
            }
    }

    private fun heard(next: RadarShown) {
        shown = next
        if (next.off) {
            offered = false
            asked = false
            val wasOn = on
            if (mode != RadarMode.OFF) {
                mode = RadarMode.OFF
                once = false
                remember(mode)
            }
            if (wasOn) unavailable()
        }
        changed()
    }

    // ----------------------------------------------------------------------------------------------------------------
    // What follows from it

    /** Something is different: what is asked, looked at, drawn and said is brought up to it. Each part does nothing where nothing is new. */
    private fun changed() {
        now = client.clock()
        offer()
        if (wanted) client.want(true)
        tick()
        look()
        show()
        watchWait()
        playOnce()
        // Last: what the client then lets go of is waited for by nobody any more.
        if (!wanted) client.want(false)
    }

    /** What is held grows old by the clock alone. */
    private fun tick() {
        val runs = wanted && front
        if (runs == (ticking != null)) return
        ticking?.cancel()
        ticking =
            if (runs) {
                scope.launch {
                    while (true) {
                        delay(TICK_MS)
                        changed()
                    }
                }
            } else {
                null
            }
    }

    /** Reads the newest picture for where the map is. */
    private fun look() {
        val picture = newest?.takeIf { wanted }
        val where = view
        val next = if (picture != null && where != null) picture.url to where else null
        if (picture == null) seen = null
        if (next == looked) return
        looked = next
        looking?.cancel()
        looking = null
        if (picture == null || where == null) return
        looking =
            scope.launch {
                val file = client.picture(picture.url)
                val bounds = shown.list?.bounds
                if (file == null || bounds == null) {
                    seen = null
                    return@launch
                }
                val plane = lay(bounds, file)
                // It can be drawn from here on, and is not to wait for what is read from it.
                changed()
                seen =
                    try {
                        withContext(working) { read(file, plane, where) }?.let { picture to it }
                    } catch (e: CancellationException) {
                        throw e
                    }
                changed()
            }
    }

    /** Where the pictures lie. If the server lays them elsewhere from now on, nothing that was cut fits any more. */
    private fun lay(
        bounds: Box,
        picture: RadarPicture,
    ): RadarGrid {
        grid?.let { if (it.bounds == bounds && it.width == picture.width && it.height == picture.height) return it }
        film.clear()
        over = null
        listed = null
        return RadarGrid(bounds, picture.width, picture.height).also { grid = it }
    }

    /** The forecast has the switch where there is something to see. */
    private fun offer() {
        val here = seen?.second
        if (asked && !shown.off && (on || here?.near == true || here?.middle == true)) {
            offered = true
            // A visible switch needs no further checks, even while the panel stays open after Hide or Off.
            asked = false
        }
    }

    private fun show() {
        val picture = newest?.takeIf { showing }
        if (picture == null) {
            if (listed == null) return
            listed = null
            player.stop()
            film.clear()
            drawn = null
            hour = null
            fetching = false
            lost = false
            over = null
            val ms = fadeMs
            surface?.hide(ms)
            fading =
                scope.launch {
                    delay(ms)
                    surface?.rest()
                }
            return
        }
        if (grid == null) return
        aim((view ?: return).view)
        val pictures = shown.list?.pictures ?: return
        if (pictures === listed) return
        listed = pictures
        lost = false
        player.list(pictures)
    }

    /** The part of the country that [box] shows is what is cut from the pictures. */
    private fun aim(box: Box) {
        val plane = grid ?: return
        val part = plane.part(box) ?: return
        film.aim(part, plane.part(box, AROUND) ?: part)
    }

    private fun draw(
        image: Bitmap,
        part: Part,
        picture: RadarTime,
    ) {
        val to = surface ?: return
        val box = over?.takeIf { it.first == part }?.second ?: grid?.box(part)?.also { over = part to it } ?: return
        fading?.cancel()
        fading = null
        to.show(image, box, fadeMs)
        if (drawn == picture) return
        drawn = picture
        // Not from within a step that is being drawn.
        scope.launch { changed() }
    }

    private fun tell(playing: RadarPlaying) {
        at = playing.at
        hour =
            if (playing.from < playing.to) {
                RadarHour(playing.from, playing.to, playing.picture.at, playing.playing)
            } else {
                null
            }
        if (fetching == playing.fetching) return
        fetching = playing.fetching
        watchWait()
    }

    /** Pictures that are on their way for longer than one that is near takes are told of. */
    private fun watchWait() {
        val waits = showing && front && state != RadarState.UNAVAILABLE && ((drawn == null && !outside) || fetching)
        if (waits == (waiting != null)) return
        waiting?.cancel()
        slow = false
        waiting =
            if (waits) {
                scope.launch {
                    delay(2L * Motion.SCREEN_MS)
                    slow = true
                }
            } else {
                null
            }
    }

    private fun playOnce() {
        if (!once || !showing || !front || covered || close || drawn == null || hour == null) return
        // The server is still fetching the hour when it asks to be asked again at once.
        if (shown.wait <= WHOLE_MS) return
        once = false
        player.play(once = true)
    }

    internal companion object {
        /** How much more than the map shows is cut, on each side: of its own size. */
        const val AROUND = 0.5

        /** Closer than this a cell of a kilometre fills much of a phone: the strip then offers to zoom out, to [WIDE]. */
        const val CLOSE = 10.0
        const val WIDE = 8.0

        /** The most pixels read from a picture, as the web does, so that the two say the same. */
        const val MOST_READ = 1_500_000L
        const val AWAY_MS = 60 * 60_000L
        const val TICK_MS = 20_000L
        const val WHOLE_MS = 10_000L
        const val MINUTE_MS = 60_000L

        /** What [picture] says of what the map shows; null where it is broken. */
        fun read(
            picture: RadarPicture,
            grid: RadarGrid,
            at: Rest,
        ): RadarSeen? {
            val here = at.seen?.middle ?: at.target
            val middle = LonLatPoint(here.lon, here.lat)
            val box = at.view
            val all = grid.part(withNear(box, middle))
            // A view as wide as this always has something no radar sees: only the middle and what is near it are looked at.
            val wide = all != null && all.pixels > MOST_READ
            val part = if (wide) grid.part(withNear(Box(middle.lon, middle.lat, middle.lon, middle.lat), middle)) else all
            // Outside the pictures altogether.
            if (part == null) return RadarSeen(wet = false, near = false, blind = true, middle = true)
            return try {
                val seen = picture.read(part, grid.part(box), grid.at(middle), wide || grid.leaves(box))
                if (wide) seen.copy(unseen = true) else seen
            } catch (_: IOException) {
                null
            } catch (_: IllegalArgumentException) {
                // A picture of another size than the first.
                null
            }
        }
    }
}

/**
 * Tells the radar what the screen knows: whether the map is in front, whether something else has it ([away]), whether the forecast is
 * open, and which base map is on.
 */
@Composable
internal fun RadarInUse(
    radar: MapRadar,
    inFront: Boolean,
    away: Boolean,
    forecastOpen: Boolean,
    satellite: Boolean,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(radar, away) { radar.away(away) }
    LaunchedEffect(radar, satellite) { radar.base(satellite) }
    LaunchedEffect(radar, forecastOpen) { radar.forecast(forecastOpen) }
    LaunchedEffect(radar, lifecycle, inFront) {
        val motion = coroutineContext[MotionDurationScale]
        radar.motion { motion?.scaleFactor == 0f }
        if (!inFront) return@LaunchedEffect
        // Nothing is asked behind another screen, in the background or with the screen off, also while a walk is recorded.
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            radar.use(true)
            try {
                awaitCancellation()
            } finally {
                radar.use(false)
            }
        }
    }
}
