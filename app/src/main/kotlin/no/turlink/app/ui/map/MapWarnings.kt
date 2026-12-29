package no.turlink.app.ui.map

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import no.turlink.app.routes.PreviewedLine
import no.turlink.app.ui.warnings.AlongRoute
import no.turlink.app.ui.warnings.WarnedHere
import no.turlink.app.ui.warnings.WarningSheetState
import no.turlink.app.warnings.ShownWarnings
import no.turlink.app.warnings.WarnedLine
import no.turlink.app.warnings.WarningsClient
import no.turlink.app.warnings.WarningsSite
import no.turlink.app.warnings.dayDate
import no.turlink.app.warnings.warnedAlong
import no.turlink.app.warnings.warnedAt
import no.turlink.app.weather.Looked
import no.turlink.app.weather.WEATHER_MIN_ZOOM

/**
 * The map screen's hold on the danger warnings (map-screen R52): the one dialog, what applies where the map looks and along the
 * route that is previewed, and when the client is told that the map is in front and that the warnings are needed. The place and
 * the route are read here and nowhere kept: nothing of them is stored, logged or sent.
 *
 * Whatever on the map screen shows warnings goes through this: [shown] for what is drawn, [sheet] for what is opened and for
 * the chosen day, [need] for what needs them.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MapWarnings(
    private val scope: CoroutineScope,
    client: WarningsClient,
    /** The place looked at (R46). */
    place: Flow<Looked?>,
    /** The line of the route or outing that is previewed; null while there is none. */
    previewed: Flow<PreviewedLine?> = flowOf(null),
    /** Where a route's line is held against the areas: never the main thread. */
    private val working: CoroutineDispatcher = Dispatchers.Default,
) {
    /** The client of the graph in force: the graph is made again after "Remove everything". */
    private val clients = MutableStateFlow(client)

    /** For what follows the answers as they come: read it again when [sheet] is another. */
    internal val client: WarningsClient get() = clients.value
    private var front = false
    private var needed = false

    /** The warnings' dialog, and in it the chosen day. Read it from here each time: a new graph brings a new one. */
    var sheet by mutableStateOf(WarningSheetState(scope, client))
        private set

    /** What the client holds, of whichever graph is in force. */
    val shown: StateFlow<ShownWarnings> =
        clients.flatMapLatest { it.shown }.stateIn(scope, SharingStarted.Eagerly, client.shown.value)

    /**
     * What applies at the place looked at today, worked out again when the answers, the day or the place change. Null where
     * there is no "here": no place yet, zoomed too far out, or a site with the warnings off.
     */
    val here: StateFlow<WarnedHere?> =
        combine(
            shown,
            // Only what decides: the camera's cell and how close it is beyond "close enough" change nothing.
            place.map { at -> at?.takeIf { it.zoom >= WEATHER_MIN_ZOOM }?.let { it.lon to it.lat } }.distinctUntilChanged(),
        ) { answers, at ->
            // Quick enough for the main thread (`WarningsMeasureTest`).
            at?.takeIf { answers.site != WarningsSite.OFF }?.let { (lon, lat) ->
                WarnedHere(answers, warnedAt(answers, lon, lat))
            }
        }.stateIn(scope, SharingStarted.Eagerly, null)

    /** A previewed line and the answers it is to be held against. */
    private class Question(
        val line: PreviewedLine,
        val shown: ShownWarnings,
    ) {
        /** What tells one question from another: the line, the part, the answers and the day, and nothing of the clock. */
        val asks =
            listOf(line.of, shown.site, shown.avalanche, shown.flood, shown.landslide, shown.weather, dayDate(0, shown.at))
    }

    /** The lines of the route last worked out: the areas remember what they found about each of them. */
    private var made: Pair<PreviewedLine.Of, List<WarnedLine>>? = null

    private val worked: Flow<AlongRoute?> =
        combine(clients, previewed.distinctUntilChanged { a, b -> a?.of == b?.of }) { client, line -> client to line }
            .flatMapLatest { (client, line) ->
                if (line == null) {
                    flowOf(null)
                } else {
                    // Which route it is changes nothing that is asked: only that something is previewed.
                    need()
                    client.shown.map { Question(line, it) }
                }
            }.distinctUntilChanged { a, b -> a?.asks == b?.asks }
            .mapLatest { question ->
                if (question == null) made = null
                question?.let { workOut(it) }
            }

    /**
     * What the previewed route runs into, with whose line and which answers it was worked out from, so that it is never said of
     * another route. Worked out again when the line, the part, the answers or the day change. Null while nothing is previewed,
     * until it has been worked out, and where the site has the warnings off.
     */
    val along: StateFlow<AlongRoute?> =
        combine(worked, shown) { along, now -> along?.copy(now = now.at) }.stateIn(scope, SharingStarted.Eagerly, null)

    private suspend fun workOut(question: Question): AlongRoute? {
        val line = question.line
        val shown = question.shown
        if (shown.site == WarningsSite.OFF) return null
        val lines =
            made?.takeIf { it.first == line.of }?.second
                ?: withContext(working) { line.lines.map(::WarnedLine) }.also { made = line.of to it }
        return AlongRoute(line.of, shown, warnedAlong(shown, lines, shown.at, working), now = shown.at)
    }

    /** Whether the map is in front of the person: nothing is asked while it is not. */
    fun use(inFront: Boolean) {
        front = inFront
        clients.value.use(inFront)
    }

    /**
     * Something needs the warnings: a layer is on, a route is previewed, or the map came close enough. Said again, the client
     * looks at the clock.
     */
    fun need() {
        needed = true
        clients.value.need()
    }

    /** The map has stopped at [zoom]: from the first stop that is close enough the sign needs the answers. */
    fun rested(zoom: Double) {
        if (!needed && zoom >= WEATHER_MIN_ZOOM) need()
    }

    /** "Remove everything", or another account: the dialog closes, and what it was opened from is gone. */
    fun close() = sheet.close()

    /** The client of the graph that is erased asks no more. [bind] follows with the new one's. */
    fun drop() {
        close()
        clients.value.use(false)
    }

    /** The graph of now, after it was made again. */
    fun bind(client: WarningsClient) {
        if (client !== clients.value) {
            close()
            clients.value.use(false)
            needed = false
            // The client first: whoever sees another sheet reads the client that goes with it.
            clients.value = client
            sheet = WarningSheetState(scope, client)
        }
        client.use(front)
    }
}
