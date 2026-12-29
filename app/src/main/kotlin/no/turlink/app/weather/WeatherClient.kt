package no.turlink.app.weather

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import no.turlink.app.recording.Zone
import no.turlink.app.recording.Zones
import no.turlink.app.trips.LonLatPoint
import kotlin.math.max

/**
 * A stale copy of a nowcast comes with its expiry already past: its cell is not asked about again at once for that. Only the
 * last answer is kept, so this holds for its cell alone: a map that goes to another cell and back asks again.
 */
internal const val RAIN_WAIT_MS = 60_000L

/**
 * What is known of the rain where the forecast on the screen is for: [rain] is null where it is not to be had. Where nothing
 * is known yet there is no [Heard] at all, so that "not available" is not said of an answer that is on its way.
 */
class Heard(
    val rain: Rain?,
)

/** The rain where the previewed outing that begins [at] does. */
class Ahead(
    val at: LonLatPoint,
    val rain: Rain,
)

/**
 * What the screen is to show. Not a data class on purpose: every showing is a new one, so that whoever draws it reads the
 * clock again with it.
 */
class Shown(
    val forecast: Forecast,
    /** No newer forecast was to be had: the screen says when this one was fetched. */
    val old: Boolean,
    /**
     * The answer's own cell, only while it may be told: what the two Yr links may include. Absent while a hidden zone or a
     * change of the zones holds it.
     */
    val cell: WeatherCell?,
    /** The clock when this was shown. */
    val at: Long,
    /** The radar's word on the same cell, or null while none is to be said yet. */
    val heard: Heard? = null,
)

/**
 * Asks our own server for the weather where the map looks, and keeps the answer: a port of `resources/js/weather/client.ts`
 * (R46). The phone never asks MET. There are two questions behind the one gate, the forecast and the rain of the next two
 * hours, each with its own answer, expiry and failures: they are asked for the same cell, the forecast first. A third, the
 * rain at the start of the outing in a route preview ([start]), must also clear every zone for a cell the map need not look at.
 *
 * What it promises (`docs/app-api.md`, "Weather" and "Rain in the next two hours"):
 * - a request carries only the two decimals of [mapWeatherCell], with the zones read again just before it leaves;
 * - a change of the zones sends nothing by itself ([WeatherMemory]);
 * - nothing is asked while the map is not in use (`look(null)`), and a newer place cancels the request on its way; a start is
 *   asked about only while its preview is shown (`start(null)` otherwise), and a change of the zones never asks for it, not
 *   even once: it can only take the answer away;
 * - the same cell is not asked again until the answer expires, and after a failure not before a wait: there is no retry loop. A
 *   `429` holds every cell of its route back, a `404` (the weather is switched off) ends the asking of it: the map's rain and
 *   the start's are one route;
 * - a start is not asked about while a walk is recorded;
 * - a forecast past its expiry is shown as old, for 6 hours while no newer one is to be had, and then no more. A nowcast is
 *   dropped 10 minutes past its expiry, unmarked, and its cell is not asked about twice within a minute.
 *
 * Nothing here logs: a cell says where the map looks. Everything runs on [scope]'s thread, and only the answer is read off it.
 */
class WeatherClient(
    private val scope: CoroutineScope,
    private val api: () -> WeatherApi,
    /** The hidden zones as stored now, or null where they cannot be read. */
    zones: suspend () -> List<Zone>?,
    private val memory: () -> WeatherMemory,
    /** Whether a walk is being recorded or paused, or that cannot be told. Asked for a start alone. */
    private val walking: suspend () -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
    parsing: CoroutineDispatcher = Dispatchers.Default,
) {
    // Check the same snapshot rule at first look and again just before sending either request.
    private val zones: suspend () -> List<Zone>? = { zones()?.takeIf(Zones::usable) }

    private val mutableShown = MutableStateFlow<Shown?>(null)

    /** What the chip and the panel show; null for nothing. */
    val shown: StateFlow<Shown?> = mutableShown.asStateFlow()

    private val mutableAhead = MutableStateFlow<Ahead?>(null)

    /** The rain at the start of the previewed outing; null for none to be said. */
    val ahead: StateFlow<Ahead?> = mutableAhead.asStateFlow()

    private var looked: Looked? = null

    /** Counts the looks, so that a slow read of the zones does not answer for an older one. */
    private var turn = 0
    private var looking: Job? = null
    private var renewal: Job? = null

    /** The cell the current view may share with Yr, once the zones have been read. */
    private var named: WeatherCell? = null

    /** The last look could not read the zones: it is to be made again at the next rest, though that is in the same cell. */
    var unread = false
        private set

    /** Where the previewed outing begins while its preview is shown, and the cell that is asked about for it. */
    private var startsAt: LonLatPoint? = null
    private var startCell: WeatherCell? = null
    private var startTurn = 0
    private var starting: Job? = null

    /** The forecast held, and the rain's answer, each with the cell it is of. */
    private var seen: Pair<WeatherCell, Held<Forecast>>? = null
    private var heard: Pair<WeatherCell, Heard>? = null

    private val mapGate =
        object : QuestionGate {
            override suspend fun zones() = this@WeatherClient.zones.invoke()

            override fun holds(
                zones: List<Zone>,
                name: String,
                cell: WeatherCell,
            ) = memory().holds(zones, name)

            override fun told(name: String) = memory().told(name)

            override fun refused() = look(looked)

            override fun due() = look(looked)
        }

    /** As [mapGate], but renew rain without revoking a still-current forecast cell every few minutes. */
    private val rainGate =
        object : QuestionGate by mapGate {
            override fun due() = renew()
        }

    /** As [mapGate], for a cell the map need not look at. */
    private val startGate =
        object : QuestionGate {
            // Read as the request is about to leave: none does while a walk is recorded.
            override suspend fun zones() = if (walking()) null else this@WeatherClient.zones.invoke()

            override fun holds(
                zones: List<Zone>,
                name: String,
                cell: WeatherCell,
            ) = memory().holdsStart(zones, name) || !cell.clearOf(zones)

            override fun told(name: String) = memory().toldStart(name)

            override fun refused() = start(startsAt)

            override fun due() = start(startsAt)
        }

    private val forecasts =
        WeatherQuestion(
            scope,
            QuestionKind(
                ask = { api().forecast(it) },
                parse = ::parseForecast,
                expires = { it.expires },
                keptFor = KEPT_AFTER_MS,
                again = { forecast, time -> if (forecast.stale || forecast.expires <= time) time + RETRY_MS else forecast.expires },
                stale = { it.stale },
                changes = ::nextHourAt,
            ),
            mapGate,
            now,
            parsing,
        ) { cell, held, _ ->
            seen = held?.let { cell to it }
            draw()
        }

    private val nowcast =
        QuestionKind(
            ask = { api().rain(it) },
            parse = ::parseRain,
            expires = { it.expires },
            keptFor = RAIN_KEPT_MS,
            again = { rain, time -> max(rain.expires, time + RAIN_WAIT_MS) },
        )

    /** The rain's route, of which the map's question and the start's are told to wait together. */
    private val rainHold = RouteHold()

    private val rains =
        WeatherQuestion(scope, nowcast, rainGate, now, parsing, rainHold) { cell, held, renewing ->
            // With no answer while one is about to be asked for, nothing is said yet: not that there is none.
            val before = heard?.takeIf { it.first == cell }?.second
            heard =
                when {
                    held == null && renewing -> null
                    before != null && before.rain === held?.answer -> cell to before
                    else -> cell to Heard(held?.answer)
                }
            // The screen is drawn again only when the rain on it changes.
            val on = mutableShown.value
            val of = seen
            if (on != null && of != null && on.heard !== rainOf(of.first)) draw()
        }

    private val starts =
        WeatherQuestion(scope, nowcast, startGate, now, parsing, rainHold) { cell, held, _ ->
            if (cell == startCell) mutableAhead.value = startsAt?.let { at -> held?.let { Ahead(at, it.answer) } }
        }

    /**
     * The map has stopped at [at], or null: it is not in use, and nothing may be asked until it is again. What was answered is
     * kept meanwhile.
     */
    fun look(at: Looked?) {
        looked = at
        val mine = ++turn
        named = null
        unread = false
        unname()
        looking?.cancel()
        renewal?.cancel()
        // What has not left waits for this look: the zones may be what changed.
        forecasts.halt(at != null)
        rains.halt(at != null)
        if (at == null) return
        looking = scope.launch { lookAt(at, mine) }
    }

    /**
     * A route preview shows a reviewed outing that begins [at], or null: no preview is before the person, and nothing may be
     * asked about a start. [mayAsk] is false for a change of the zones.
     */
    fun start(
        at: LonLatPoint?,
        mayAsk: Boolean = true,
    ) {
        startsAt = at
        val mine = ++startTurn
        starting?.cancel()
        starts.halt(at != null)
        // Another start's rain is never said of this one.
        if (at == null || mutableAhead.value?.at != at) mutableAhead.value = null
        if (at == null) {
            startCell = null
            return
        }
        starting =
            scope.launch {
                val walks = walking()
                val known = zones()
                if (mine != startTurn) return@launch
                val there = Looked(at.lat, at.lon, WEATHER_MIN_ZOOM)
                val name = cellOf(there)
                // Judged also during a walk, so that the memory knows which start was on show.
                val holding = known != null && memory().holdsStart(known, name)
                known?.let(starts::dropReached)
                val cell = mapWeatherCell(there, known)?.takeIf { !walks && it.clearOf(known) }
                if (cell != startCell) mutableAhead.value = null
                startCell = cell
                if (cell == null) starts.drop() else starts.consider(cell, name, holding || !mayAsk)
            }
    }

    /** The zones may say something else now: what is looked at is judged again, and a start without being asked about. */
    fun zonesChanged() {
        look(looked)
        start(startsAt, mayAsk = false)
    }

    /** A map made anew: what this load had seen is nothing to the one before (R46). */
    fun newLoad() = memory().newLoad()

    /** The app, not the person, has taken the map to [cells] ([WeatherMemory.appWent]). */
    fun appWent(
        cells: Set<String>,
        stoodOn: Set<String>,
    ) = memory().appWent(cells, stoodOn)

    /**
     * The camera is thrown away, since the map is another owner's or the device is being erased: what was asked and answered
     * about the place goes from the screen and from here, and the next map is a new load. What the phone stores stays.
     */
    fun moveForgotten() {
        look(null)
        start(null)
        forecasts.forgetAnswer()
        rains.forgetAnswer()
        starts.forgetAnswer()
        clear()
        newLoad()
    }

    /**
     * "Remove everything from this device": what was asked and answered is a record of where the map looked. What is kept on the
     * phone is [WeatherMemory]'s, which the erase sees to.
     */
    fun forget() {
        turn++
        looked = null
        looking?.cancel()
        renewal?.cancel()
        start(null)
        forecasts.forget()
        rains.forget()
        starts.forget()
        named = null
        clear()
    }

    private suspend fun lookAt(
        at: Looked,
        mine: Int,
    ) {
        val known = zones()
        if (mine != turn) return
        unread = known == null
        val name = cellOf(at)
        val holding = known != null && memory().holds(known, name, at.camera ?: name)
        val cell = mapWeatherCell(at, known)
        named = cell?.takeIf { !holding && it.clearOf(known) }
        if (cell == null) {
            forecasts.drop()
            rains.drop()
            clear()
            return
        }
        // Both wait as long, so the forecast, considered first, leaves first.
        forecasts.consider(cell, name, holding)
        rains.consider(cell, name, holding)
    }

    /**
     * The rain's time has come, which is every few minutes while the map is shown. The zones are judged as by a look, but the
     * cell stays on the screen meanwhile. If it can no longer go to Yr the ordinary look revokes it at once.
     */
    private fun renew() {
        val mine = turn
        renewal?.cancel()
        renewal =
            scope.launch {
                val known = zones()
                val at = looked
                if (mine != turn || at == null) return@launch
                val name = cellOf(at)
                val holding = known != null && memory().holds(known, name, at.camera ?: name)
                val cell = mapWeatherCell(at, known)
                if (cell == null || holding || named?.clearOf(known) == false) return@launch look(at)
                rains.consider(cell, name, false)
            }
    }

    /** Recheck on a press of either Yr link. A slow read must never authorise an earlier view or a changed zone. */
    internal suspend fun cellForYr(): WeatherCell? {
        val cell = shown.value?.cell ?: return null
        val mine = turn
        val known = zones() ?: return null
        return cell.takeIf { mine == turn && shown.value?.cell == it && memory().sameZones(known) && it.clearOf(known) }
    }

    /** The rain said is of the same cell as the forecast on the screen, or none is. */
    private fun rainOf(cell: WeatherCell) = heard?.takeIf { it.first == cell }?.second

    private fun draw() {
        mutableShown.value =
            seen?.let { (cell, held) ->
                Shown(held.answer, held.old, cell.takeIf { it == named }, now(), rainOf(cell))
            }
    }

    /** Takes all of it off the screen: nothing may be shown of where the map looks. */
    private fun clear() {
        seen = null
        heard = null
        mutableShown.value = null
    }

    private fun unname() {
        val now = mutableShown.value ?: return
        if (now.cell != null) mutableShown.value = Shown(now.forecast, now.old, null, now.at, now.heard)
    }
}
