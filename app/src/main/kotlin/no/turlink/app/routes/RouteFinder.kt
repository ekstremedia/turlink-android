package no.turlink.app.routes

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import no.turlink.app.trips.Box
import no.turlink.app.trips.Boxes
import no.turlink.app.trips.LonLatPoint
import kotlin.math.max

/** What can be looked at or chosen among. */
sealed interface RoutePick {
    val id: String

    /** A row of the list. */
    data class Listed(
        val row: RouteRow,
    ) : RoutePick {
        override val id get() = row.id
    }

    /** A route that is in no list, as the map's paths know it, or an outing of one. */
    data class Unlisted(
        override val id: String,
        /** What the map calls it; null for a path with neither a name nor a number. */
        val title: String? = null,
        val outing: RouteOuting? = null,
        /** The route itself is meant, though there are outings of it. */
        val itself: Boolean = false,
        /** Opened from the favourites of "Mine and shared" (R51), over which its preview stands. */
        val favourite: Boolean = false,
        /** The tile selection is not the search API's detail-piece number. */
        val hit: PathHit? = null,
        /** About the trip can return to a followed part only within the original publication. */
        val followed: MarkedRoute? = null,
    ) : RoutePick
}

/**
 * The line of what is previewed, or of the part that is looked at, for what is worked out along it (the danger warnings,
 * map-screen R52): the whole line once it is here, until then the preview's coarse one. A coarse line can run into a warning,
 * but never tells that there is none.
 */
class PreviewedLine(
    val of: Of,
    val lines: List<List<LonLatPoint>>,
) {
    /** Whose line it is and how good: two of the same have the same [lines]. */
    data class Of(
        val id: String,
        val part: Int?,
        val revision: String,
        /** [lines] are the whole line, at full detail. */
        val whole: Boolean = false,
        /** The whole line could not be had, or does not say which of it is the part's. */
        val lost: Boolean = false,
    )
}

/** The route that is looked at. */
data class OpenRoute(
    val pick: RoutePick,
    /** Null until the answer is there; [problem] says why there is none. */
    val preview: RoutePreview? = null,
    val problem: RouteProblem? = null,
    /** The line at full detail, once it has come. Without it the preview's own picture is drawn, and nothing is said. */
    val whole: RouteWhole? = null,
    /** It was asked for and did not come: it is not on its way. */
    val wholeLost: Boolean = false,
    /** What walkers have written about it; null until that has come. */
    val messages: List<RouteMessage>? = null,
    /** They were asked for and did not come, which is not the same as none. */
    val messagesLost: Boolean = false,
    /** The part that is looked at of a route in parts: its place in [RoutePreview.parts]. */
    val part: Int? = null,
    val press: RoutePress? = null,
) {
    val loading: Boolean get() = preview == null && problem == null

    /** Opened from a favourite: it is looked at in "Mine and shared", with nothing else of the public view (R51). */
    val favourite: Boolean get() = (pick as? RoutePick.Unlisted)?.favourite == true

    /** The route, or the part of it that is chosen as a route of its own. */
    val looked: RoutePreview? = preview?.let { RouteLines.lookedAt(it, part) }

    /** What the map says of it; null where it cannot be followed. */
    val course: RouteCourse? = looked?.let { RouteCourse.of(it) }

    /** What following [line] needs to keep of what is looked at. */
    fun marked(line: RouteLine): MarkedRoute {
        val summary = checkNotNull(looked).summary
        val day = looked.notice.sourceDay
        val walker = looked.notice.takeIf { it.byWalker }
        val story = RouteStory(looked)
        if (summary.outing) {
            return MarkedRoute(
                summary.id,
                finish = line.finish,
                turnsAt = line.turnsAt,
                sourceDay = day,
                walker = walker,
                story = story,
            )
        }
        return MarkedRoute(
            summary.id,
            part,
            closed = summary.shape == RouteShape.LOOP,
            sourceDay = day,
            ways = line.branches,
            story = story,
        )
    }

    /** What is drawn of the route: its lines, each with the part it belongs to (null outside the told parts). */
    val lines: List<Pair<Int?, List<LonLatPoint>>>
        get() {
            val shown = preview ?: return emptyList()
            val full = whole ?: return partLines(shown).ifEmpty { shown.lines.map { null to it } }
            var at = 0
            val ofParts = full.partLines.orEmpty().flatMapIndexed { index, count -> List(count) { index to full.lines[at++] } }
            return ofParts + full.lines.drop(at).map { null to it }
        }

    private fun partLines(shown: RoutePreview) = shown.parts.flatMapIndexed { index, part -> part.lines.map { index to it } }

    /** The line of what is looked at; null until the preview has come. */
    val previewed: PreviewedLine?
        get() {
            val coarse = looked ?: return null
            // A whole line of no points is none: nothing would be found along it.
            val full = whole?.let(::cut)?.takeIf { lines -> lines.any { it.isNotEmpty() } }
            val lost = wholeLost || (whole != null && full == null)
            return PreviewedLine(PreviewedLine.Of(pick.id, part, coarse.revision, full != null, lost), full ?: coarse.lines)
        }

    /** What of the whole line is the part's that is looked at; null where [full] does not say. */
    private fun cut(full: RouteWhole): List<List<LonLatPoint>>? {
        val at = part ?: return full.lines
        val counts = full.partLines ?: return null
        val count = counts.getOrNull(at) ?: return null
        return full.lines.drop(counts.take(at).sum()).take(count)
    }

    /** What the camera shows: the chosen part, or all of it. Null while nothing is known of where it is. */
    val bounds: Box?
        get() {
            val chosen = part?.let { preview?.parts?.getOrNull(it) }
            if (chosen != null) return Boxes.boundsOf(chosen.lines)
            return (pick as? RoutePick.Listed)?.row?.summary?.bounds ?: preview?.summary?.bounds
        }
}

/** What the public view of the finder shows ("Turruter"). */
data class RouteFinderState(
    val activities: List<RouteActivity> = listOf(RouteActivity.WALKING),
    /** The name as typed. */
    val text: String = "",
    val status: Status = Status.IDLE,
    /** Why the last search has no answer. It is said until the next one is answered, or has been long about it. */
    val problem: RouteProblem? = null,
    /** The routes that have come; null before an answer. They stay while the next answer is on its way. */
    val rows: List<RouteRow>? = null,
    /** The name and activities [rows] are of. Another one starts the list at its top. */
    val asked: Asked? = null,
    /** Where the device was when the search was answered: what a row's distance is measured from. */
    val from: LonLatPoint? = null,
    val total: Int? = null,
    /** How many of [total] are in the area, where a name was looked for in the whole catalogue. */
    val inArea: Int? = null,
    val rest: Rest = Rest.DONE,
    val restProblem: RouteProblem? = null,
    val notice: RouteNotice? = null,
    /** The rows are of the middle of a view too large to search as a whole. */
    val middle: Boolean = false,
    /** The search on its way has been long about it. */
    val late: Boolean = false,
    /** A search that found nothing may be asked again for twice the side. */
    val canWiden: Boolean = false,
    /** Between pressing Search a wider area and finding a route or reaching a stopping point. */
    val widening: Boolean = false,
    /** The seconds the server asked to wait, while they last. */
    val waitS: Long? = null,
    /** The routes on one spot of the map, to choose among by name. */
    val choices: List<RoutePick>? = null,
    val open: OpenRoute? = null,
    /** A lightweight, in-memory preview. It never moves the camera or starts a report or gallery read. */
    val card: OpenRoute? = null,
    /** Where the paths' tiles are; null while they may not or cannot be drawn. */
    val tiles: RouteTiles? = null,
) {
    enum class Status { IDLE, WAITING_FOR_MAP, SEARCHING, ANSWERED, FAILED }

    /** How the answers after the first go. */
    enum class Rest { DONE, COMING, STOPPED }

    data class Asked(
        val text: String,
        val activities: List<RouteActivity>,
    )

    val named: Boolean get() = asked?.text?.isNotEmpty() == true

    /** There are paths to see on a map that is near enough: the tiles', or a walker's, which do not need any. */
    val hasPaths: Boolean get() = tiles != null || rows.orEmpty().any { it.walkerPath.isNotEmpty() }

    val everyActivity: Boolean get() = activities.size == RouteActivity.entries.size
}

/** What the finder reads of the app around it. */
interface RouteFinderDeps {
    val client: RouteClient

    /** The ground the map shows beside the panel, as it last came to rest; null while there is no map. */
    fun view(): Box?

    /** Move the map one level out around the visible ground, or return false if no wider view is possible. */
    fun stepOut(): Boolean

    fun position(): LonLatPoint?

    /** Follows what was pressed, and closes the finder; says itself where the phone would not. */
    suspend fun follow(start: RouteStart)

    /** The map follows the position, so its moves are a walk's, which is not to be sent step by step. */
    fun followed(): Boolean

    /** What is typed, as the server is asked it ([RouteWords.askedText]). */
    fun askedText(text: String): String

    /** A clock that only goes forward. */
    fun now(): Long

    /** What is looked at has its answer. Says the id to open in its place, where a favourite's outing has lapsed (R51). */
    suspend fun previewed(
        pick: RoutePick,
        preview: RoutePreview,
    ): String? = null

    /** The catalogue has nothing under what is looked at. Says the id to open in its place, where there is one (R51). */
    suspend fun lost(pick: RoutePick): String? = null
}

/**
 * The public view of the finder, without a screen: what is asked of the catalogue and when, the rows, and the route that is looked at. A
 * port of `resources/js/routes/finder.ts` (`docs/map-screen.md`, "As built (the web's route finder)"), so the two clients ask alike.
 *
 * Opening it makes one search, of what the map shows. After that **the list follows the map**: when it has rested and shows another area.
 * A press, a changed activity and a changed name ask too. The rows stay until the answer is there. After the first 50 the rest are asked
 * for by themselves. While a route is looked at nothing is asked for the map.
 *
 * All of it runs on [scope]'s one thread. It keeps nothing on the device and logs nothing.
 */
class RouteFinder(
    private val deps: RouteFinderDeps,
    private val scope: CoroutineScope,
) {
    private val mutable = MutableStateFlow(RouteFinderState())
    val state: StateFlow<RouteFinderState> = mutable.asStateFlow()
    private val now get() = mutable.value

    // Search permission comes from the visible screen. A held list can restore its rows without sending a view.
    private var listing = false
    private var retained = false
    private val cards = mutableMapOf<RoutePick, OpenRoute>()

    private var asked: RouteArea? = null

    /** What the name and the activities of the last search were. */
    private var askedFor: RouteFinderState.Asked? = null

    /** The area the map showed when it was last asked about: what it is compared with. */
    private var baseline: Box? = null
    private var revision: String? = null
    private var cursor: String? = null
    private var lastSearchAt: Long? = null

    /** The area is asked about once more though it is the same: after a wait, and when the network is back. */
    private var anew = false

    /** The map moved: the rest of a long answer waits until it has stood still. */
    private var stillFrom = 0L
    private var hurried = false

    private var search: Job? = null
    private var typing: Job? = null
    private var settling: Job? = null
    private var waiting: Job? = null
    private var opening: Job? = null
    private var following: Job? = null
    private var tiles: Job? = null
    private var tilesEnabled = false

    // ----------------------------------------------------------------------------------------------------------------
    // What the screen says

    /** Only an explicit public list may ask about an area, including on retry, on a delay and between pages. */
    fun show(
        listing: Boolean,
        retained: Boolean = listing,
    ) {
        if (listing == this.listing && retained == this.retained) return
        stopWidening()
        this.listing = listing
        this.retained = retained
        when {
            !retained -> close()
            !listing -> holdList()
            else -> resumeList()
        }
    }

    /** A preview, including one just reopened from its name, asks for no list until Back. */
    private fun resumeList() {
        if (!listing || now.open != null || now.choices != null) return
        if (now.status == RouteFinderState.Status.IDLE || waitsForMap()) return begin()
        rested()
        askForTyped()
    }

    /** Forgets all of it and, where the finder is open, begins anew: another account. */
    fun restart() {
        val keep = retained
        val resume = listing
        show(false)
        show(resume, keep)
    }

    /** The map has come to rest, or the panel leaves another part of it in sight. */
    fun viewChanged() {
        if (!listing || now.open != null || now.choices != null) return
        if (waitsForMap()) return begin()
        val view = deps.view() ?: return
        // If the camera could not zoom out, the same rest must not keep the button busy indefinitely.
        if (now.widening && now.status == RouteFinderState.Status.ANSWERED && !showsAnother(view)) stopWidening()
        if (!deps.followed() || showsAnother(view)) stillFrom = deps.now()
        rested()
    }

    /** The network is back: what it failed is asked once more. */
    fun online() {
        if (now.tiles == null) askTiles()
        if (now.problem != RouteProblem.NO_NETWORK) return
        anew = true
        rested()
    }

    /** The list is near its end: the rest is not waited with. */
    fun nearEnd() {
        hurried = true
    }

    fun type(text: String) {
        stopWidening()
        val limited = if (text.codePointCount(0, text.length) <= TEXT_MAX) text else text.substring(0, text.offsetByCodePoints(0, TEXT_MAX))
        mutable.update { it.copy(text = limited) }
        later(TYPING_MS)
    }

    /** The keyboard's search key. */
    fun submit() {
        stopWidening()
        settle(insist = true)
    }

    /** None chosen is all of them; from all of them one press takes that one alone. */
    fun toggle(activity: RouteActivity) {
        val next =
            when {
                now.everyActivity -> listOf(activity)
                activity in now.activities -> now.activities - activity
                else -> now.activities + activity
            }
        choose(next)
    }

    fun everyActivity() = choose(RouteActivity.entries)

    private fun choose(activities: List<RouteActivity>) {
        stopWidening()
        val some = RouteActivity.entries.filter { it in activities }.ifEmpty { RouteActivity.entries }
        mutable.update { it.copy(activities = some) }
        later(COALESCE_MS)
    }

    /** "Search all activities", after a name that nothing was found for: at once. */
    fun searchEveryActivity() {
        stopWidening()
        mutable.update { it.copy(activities = RouteActivity.entries) }
        settle(insist = true)
    }

    /** Let each successful empty answer move the map one step. Its ordinary rest is what makes the next search. */
    fun widen() {
        if (now.widening || !stepOut()) return
        mutable.update { it.copy(widening = true) }
    }

    private fun stepOut(): Boolean {
        if (!listing || !now.canWiden || now.status != RouteFinderState.Status.ANSWERED) return false
        if (now.open != null || now.choices != null || now.waitS != null || wanted() != now.asked) return false
        val view = deps.view() ?: return false
        return !showsAnother(view) && RouteAreas.canWiden(view) && deps.stepOut()
    }

    /** A gesture, a new search or leaving the list ends the request to keep zooming out. */
    fun stopWidening() {
        if (now.widening) mutable.update { it.copy(widening = false) }
    }

    /** The one button of a state that did not answer: of the route that is looked at, else of the search. */
    fun retry() {
        val open = now.open
        if (open != null) return fetchPreview(open.pick, latest = false)
        val view = deps.view()
        again(asked.takeUnless { now.waitS != null || (view != null && showsAnother(view)) })
    }

    /** The one button of a list that did not all come. Another publication has no rest to give, and is searched again. */
    fun fetchRest() {
        if (!listing ||
            now.open != null ||
            now.choices != null ||
            now.rest != RouteFinderState.Rest.STOPPED ||
            now.waitS != null ||
            search?.isActive == true
        ) {
            return
        }
        if (now.restProblem == RouteProblem.STALE) return again(asked)
        search = scope.launch { takeRest() }
    }

    /** One or several routes were pressed on the map, the nearest first. Several are listed, to choose one by name. */
    fun press(found: List<RoutePick.Unlisted>) {
        if (!listing || found.isEmpty()) return
        holdList()
        stopWidening()
        val rows = now.rows.orEmpty()
        val picks =
            found
                .map { hit ->
                    // The list has one row for a route and an outing that is all of it: the outing's.
                    val row = rows.firstOrNull { it.id == hit.id || (it.summary.routeId == hit.id && it.summary.coversRoute) }
                    row?.let { RoutePick.Listed(it) } ?: hit
                }.distinctBy { it.id }
        closeRoute()
        if (picks.size == 1) return select(picks.single())
        mutable.update { it.copy(choices = picks.sortedBy { pick -> pick !is RoutePick.Listed }) }
    }

    fun select(pick: RoutePick) {
        stopWidening()
        holdList()
        following?.cancel()
        fetchPreview(pick, latest = false)
    }

    /**
     * A favourite of "Mine and shared" (R51) is looked at, by its id alone, as a route no search lists: no area is sent, and the route
     * itself is meant.
     */
    fun openFavourite(
        id: String,
        title: String?,
    ) {
        mutable.update { it.copy(choices = null) }
        select(RoutePick.Unlisted(id, title, itself = true, favourite = true))
    }

    /** "Mine and shared" is left, and what a favourite opened over it goes with it. */
    fun closeFavourite() {
        if (now.open?.favourite == true) closeRoute()
    }

    /**
     * "Follow the route": the line of what is looked at, in its revision. It is held against the preview and followed at once; where it
     * cannot be, what is followed already goes on. Going back, another route and closing call it off.
     */
    fun follow() {
        val open = now.open ?: return
        val looked = open.looked?.takeIf { it.summary.follow } ?: return
        val rests =
            open.press == RoutePress.Loading || (open.press as? RoutePress.Failed)?.why == RouteProblem.THROTTLED && now.waitS != null
        if (rests) return
        val section =
            open.part?.let {
                open.preview
                    ?.parts
                    ?.getOrNull(it)
                    ?.section
            }
        changeOpen(open.pick) { it.copy(press = RoutePress.Loading) }
        following?.cancel()
        following =
            scope.launch {
                when (val outcome = deps.client.line(looked, section)) {
                    is RouteOutcome.Ok -> {
                        deps.follow(RouteStart(open.marked(outcome.value), looked.summary, outcome.value))
                        changeOpen(open.pick) { it.copy(press = null) }
                    }
                    is RouteOutcome.Failed -> pressFailed(open.pick, outcome)
                }
            }
    }

    private fun pressFailed(
        pick: RoutePick,
        failed: RouteOutcome.Failed,
    ) {
        when (failed.why) {
            // Another publication: what it says now is shown, and it takes another press.
            RouteProblem.STALE -> {
                fetchPreview(pick, latest = true)
                changeOpen(pick) { it.copy(press = RoutePress.Updated) }
                return
            }
            RouteProblem.NOT_FOUND -> {
                drop(pick.id)
                changeOpen(pick) { it.copy(preview = null, problem = failed.why, press = null) }
                return
            }
            RouteProblem.THROTTLED -> holdOff(failed.waitS)
            else -> Unit
        }
        changeOpen(pick) { it.copy(press = RoutePress.Failed(failed.why, failed.reason)) }
    }

    /** A part of the route that is looked at, by its place in the preview, or with null the whole route again. */
    fun choosePart(part: Int?) {
        following?.cancel()
        mutable.update { state ->
            val open = state.open ?: return@update state
            if (part != null &&
                open.preview?.parts?.getOrNull(part) == null
            ) {
                state
            } else {
                state.copy(open = open.copy(part = part, press = null))
            }
        }
    }

    /** One step back: from a part to its route, from a route to where it was chosen. False where there is no step to take. */
    fun back(): Boolean {
        val state = now
        when {
            state.open?.part != null -> choosePart(null)
            state.open != null -> closeRoute()
            state.choices != null -> mutable.update { it.copy(choices = null) }
            else -> return false
        }
        resumeList()
        return true
    }

    /** The search field and rows stay in memory while this list is behind another screen. */
    private fun holdList() {
        following?.cancel()
        if (now.open?.press == RoutePress.Loading) mutable.update { it.copy(open = it.open?.copy(press = null)) }
        settling?.cancel()
        typing?.cancel()
        if (search?.isActive == true) {
            search?.cancel()
            anew = true
        }
    }

    private fun close() {
        cards.clear()
        listOf(search, typing, settling, waiting, opening, following).forEach { it?.cancel() }
        asked = null
        askedFor = null
        baseline = null
        revision = null
        cursor = null
        anew = false
        // What was chosen stays while the app lives; what was found does not.
        mutable.value = RouteFinderState(activities = now.activities, tiles = now.tiles)
    }

    // ----------------------------------------------------------------------------------------------------------------
    // When it asks

    private fun wanted() = RouteFinderState.Asked(now.text.trim(), now.activities)

    private fun waitsForMap() = now.status == RouteFinderState.Status.WAITING_FOR_MAP

    private fun areaFor(view: Box) = RouteAreas.of(view, named = now.text.isNotBlank())

    private fun begin() = again(null)

    /** Asks about [last] again, or anew about what the map shows: where there is none to keep to, or only a name that is gone had it asked. */
    private fun again(last: RouteArea?) {
        if (!listing) return
        if (last != null && !(last.forName && now.text.isBlank())) return run(last)
        val view = deps.view()
        if (view == null) mutable.update { it.copy(status = RouteFinderState.Status.WAITING_FOR_MAP) } else run(areaFor(view))
    }

    private fun showsAnother(view: Box): Boolean {
        val before = baseline ?: return false
        return RouteAreas.movedAway(before, areaFor(view).box, if (deps.followed()) RouteAreas.FOLLOWED_SHARE else RouteAreas.NEAR_SHARE)
    }

    private fun wasTooLarge() = now.problem == RouteProblem.TOO_WIDE || now.problem == RouteProblem.INVALID

    /** Looks at the map once it has rested, and at least a second after the search before. */
    private fun rested() {
        settling?.cancel()
        settling =
            scope.launch {
                val soon = lastSearchAt?.let { it + APART_MS - deps.now() } ?: 0L
                delay(max(SETTLE_MS, soon))
                val held = !listing || now.open != null || now.choices != null || now.waitS != null
                if (!held) askView()
            }
    }

    private fun askView() {
        val view = deps.view() ?: return
        if (now.status == RouteFinderState.Status.IDLE || waitsForMap()) return
        val area = areaFor(view)
        val before = baseline
        // After a view that was too large, anything that can be searched. A failure is measured as an answer is.
        val due =
            if (wasTooLarge()) {
                RouteGate.fits(area.box)
            } else {
                anew ||
                    before == null ||
                    showsAnother(view) ||
                    // After "too many" the person was told to zoom in: any zoom is worth a search then.
                    (now.problem == RouteProblem.TOO_BROAD && RouteAreas.smaller(area.box, before))
            }
        if (due) run(area, followed = true)
    }

    /** What was typed just before a route was pressed still counts. */
    private fun askForTyped() {
        if (wanted() != askedFor && now.status == RouteFinderState.Status.ANSWERED) later(COALESCE_MS)
    }

    private fun later(ms: Long) {
        typing?.cancel()
        typing =
            scope.launch {
                delay(ms)
                settle(insist = false)
            }
    }

    /** Asks for what the field and the sheet now say, if that is not what was asked for last. */
    private fun settle(insist: Boolean) {
        typing?.cancel()
        val status = now.status
        if (status == RouteFinderState.Status.IDLE || waitsForMap()) return
        if (wanted() == askedFor && (!insist || status != RouteFinderState.Status.FAILED)) return
        val view = deps.view()
        again(asked.takeUnless { wasTooLarge() || (view != null && showsAnother(view)) })
    }

    // ----------------------------------------------------------------------------------------------------------------
    // One search, and the rest of it

    /** [followed]: asked because the map moved. */
    private fun run(
        area: RouteArea,
        followed: Boolean = false,
    ) {
        if (!listing || now.open != null || now.choices != null) return
        typing?.cancel()
        settling?.cancel()
        search?.cancel()
        lastSearchAt = deps.now()
        // The same area asked about again (a name, the activities, once more) changes nothing of what the map is compared with.
        if (area != asked) baseline = deps.view()?.let { areaFor(it).box }
        val want = wanted()
        asked = area
        askedFor = want
        anew = false
        hurried = false
        stillFrom = deps.now()
        // The list on show has all of its search's routes, which an answer may find it can keep.
        val whole = now.rest == RouteFinderState.Rest.DONE
        val kept = followed && want == now.asked
        val wasSearching = now.status == RouteFinderState.Status.SEARCHING
        mutable.update {
            it.copy(
                status = RouteFinderState.Status.SEARCHING,
                late = wasSearching && it.late,
                rest = if (it.rest == RouteFinderState.Rest.COMING) RouteFinderState.Rest.STOPPED else it.rest,
                restProblem = null,
            )
        }
        search =
            scope.launch {
                val lateness =
                    launch {
                        delay(LATE_MS)
                        mutable.update { it.copy(late = true) }
                    }
                val outcome =
                    deps.client.search(
                        area.box,
                        want.text.takeIf { it.isNotEmpty() }?.let(deps::askedText),
                        want.activities,
                        FIRST_ROWS,
                    )
                lateness.cancel()
                when (outcome) {
                    is RouteOutcome.Failed -> refused(outcome, want)
                    is RouteOutcome.Ok -> {
                        take(outcome.value, area, want, kept && whole)
                        if (now.widening && !stepOut()) stopWidening()
                        if (now.rest != RouteFinderState.Rest.COMING) return@launch
                        if (kept) awaitStill()
                        takeRest()
                    }
                }
            }
    }

    private fun take(
        page: RoutePage,
        area: RouteArea,
        want: RouteFinderState.Asked,
        mayKeep: Boolean,
    ) {
        revision = page.revision
        cursor = page.cursor
        val middle = RouteAreas.middle(area.box)
        val rows = placed(page.rows, after = emptyList(), page.inArea, middle).distinctBy { it.id }
        // A move that ends in the same routes keeps the whole list, and does not shrink it to its first rows.
        val same = mayKeep && sameList(page, rows)
        val fresh = rows.associateBy { it.id }
        mutable.update { state ->
            state.copy(
                status = RouteFinderState.Status.ANSWERED,
                problem = null,
                late = false,
                rows =
                    if (same) {
                        state.rows?.map { fresh[it.id] ?: placed(it, elsewhere = it.awayM != null, middle) }
                    } else {
                        rows
                    },
                asked = want,
                from = deps.position(),
                total = page.total,
                inArea = page.inArea,
                rest = if (page.cursor == null || same) RouteFinderState.Rest.DONE else RouteFinderState.Rest.COMING,
                notice = page.notice,
                middle = area.middle,
                // Where the whole catalogue was looked in, a wider area would find no more.
                canWiden = rows.isEmpty() && page.cursor == null && page.inArea == null && RouteAreas.canWiden(area.box),
            )
        }
    }

    /**
     * The [rows] of an answer that come [after] others, each with whether it is elsewhere. The first [inArea] are not, save for the walkers'
     * among them that say so themselves: walkers' routes come first wherever they are, and then the catalogue's.
     */
    private fun placed(
        rows: List<RouteRow>,
        after: List<RouteRow>,
        inArea: Int?,
        middle: LonLatPoint,
    ): List<RouteRow> {
        var left = (inArea ?: Int.MAX_VALUE) - after.count { it.awayM == null }
        return rows.map { placed(it, elsewhere = it.walkerElsewhere || left-- <= 0, middle) }
    }

    private fun placed(
        row: RouteRow,
        elsewhere: Boolean,
        middle: LonLatPoint,
    ): RouteRow = row.copy(awayM = if (elsewhere) RouteAreas.metresBetween(middle, row.marker) else null)

    /** Whether an answer has the routes of the list, all of it, in its order. */
    private fun sameList(
        page: RoutePage,
        rows: List<RouteRow>,
    ): Boolean {
        val before = now.rows ?: return false
        if (page.total != now.total || page.inArea != now.inArea || page.notice != now.notice) return false
        // A walker can take a route back or change it at any time, which the revision of the answer does not tell.
        if (before.drop(rows.size).any { it.summary.byWalker }) return false
        // Of an answer with more to come, the number that match says whether the rest are as many.
        val longEnough = if (page.cursor != null) page.total != null && rows.size <= before.size else rows.size == before.size
        return longEnough && rows.indices.all { rows[it].id == before[it].id && rows[it].walkerElsewhere == before[it].walkerElsewhere }
    }

    /** Waits until the map has stood still a while after its move, or the list asks for more. */
    private suspend fun awaitStill() {
        while (!hurried && deps.now() - stillFrom < STILL_MS) delay(STILL_STEP_MS)
    }

    /** Asks for one answer after another until all are there, adding each at the end of the list. */
    private suspend fun takeRest() {
        val area = asked ?: return
        val want = askedFor ?: return
        mutable.update { it.copy(rest = RouteFinderState.Rest.COMING, restProblem = null) }
        while (true) {
            if (!listing || now.open != null || now.card != null) return
            val from = cursor ?: break
            val outcome =
                deps.client.search(area.box, want.text.takeIf { it.isNotEmpty() }?.let(deps::askedText), want.activities, MORE_ROWS, from)
            if (outcome is RouteOutcome.Failed) {
                if (stopsAll(outcome.why)) return refused(outcome, want)
                if (outcome.why == RouteProblem.THROTTLED) holdOff(outcome.waitS)
                return mutable.update { it.copy(rest = RouteFinderState.Rest.STOPPED, restProblem = outcome.why) }
            }
            val page = (outcome as RouteOutcome.Ok).value
            if (page.revision != revision) {
                return mutable.update { it.copy(rest = RouteFinderState.Rest.STOPPED, restProblem = RouteProblem.STALE) }
            }
            cursor = page.cursor
            val middle = RouteAreas.middle(area.box)
            mutable.update { state ->
                val had = state.rows.orEmpty()
                val held = had.mapTo(HashSet()) { it.id }
                val more = placed(page.rows, after = had, state.inArea, middle)
                state.copy(rows = had + more.filter { held.add(it.id) })
            }
        }
        mutable.update { it.copy(rest = RouteFinderState.Rest.DONE) }
    }

    /** A walk: what was found goes, and the paths too. */
    private fun stopsAll(why: RouteProblem) = why == RouteProblem.RECORDING || why == RouteProblem.UNREAD

    /** What a refused search means for the list: it stays only while it is of the same name and activities. */
    private fun refused(
        failed: RouteOutcome.Failed,
        want: RouteFinderState.Asked,
    ) {
        if (failed.why == RouteProblem.THROTTLED) holdOff(failed.waitS)
        val stops = stopsAll(failed.why)
        mutable.update {
            val drops = stops || want != it.asked
            it.copy(
                status = RouteFinderState.Status.FAILED,
                problem = failed.why,
                late = false,
                rows = if (drops) null else it.rows,
                asked = if (drops) null else it.asked,
                total = if (drops) null else it.total,
                inArea = if (drops) null else it.inArea,
                rest = if (drops) RouteFinderState.Rest.DONE else it.rest,
                notice = if (drops) null else it.notice,
                canWiden = false,
                widening = false,
                tiles = if (stops) null else it.tiles,
            )
        }
        // The map may have been zoomed in while it was on its way, which is then to be asked about.
        val view = deps.view()
        val before = baseline
        if (failed.why == RouteProblem.TOO_BROAD &&
            view != null &&
            before != null &&
            RouteAreas.smaller(areaFor(view).box, before)
        ) {
            rested()
        }
    }

    /** Counts down what the server asked to wait. A search that was told to wait is asked once more after it. */
    private fun holdOff(seconds: Long) {
        waiting?.cancel()
        waiting =
            scope.launch {
                for (left in seconds downTo 1) {
                    mutable.update { it.copy(waitS = left) }
                    delay(SECOND_MS)
                }
                mutable.update { it.copy(waitS = null) }
                if (now.problem == RouteProblem.THROTTLED) anew = true
                rested()
            }
    }

    // ----------------------------------------------------------------------------------------------------------------
    // The paths, and the route that is looked at

    /** The base map has drawn and public discovery is allowed. This never sends an area. */
    fun showTiles(enabled: Boolean) {
        if (tilesEnabled == enabled) return
        tilesEnabled = enabled
        if (enabled) {
            askTiles()
        } else {
            tiles?.cancel()
            mutable.update { it.copy(tiles = null) }
        }
    }

    /** A tile returned 404. Late misses from the previous publication must not refresh its replacement. */
    fun tilesGone(prefix: String) {
        if (now.tiles?.url?.substringBefore("{z}") == prefix) askTiles()
    }

    private fun askTiles() {
        if (!tilesEnabled || tiles?.isActive == true) return
        tiles =
            scope.launch {
                when (val outcome = deps.client.tiles()) {
                    is RouteOutcome.Ok -> mutable.update { it.copy(tiles = outcome.value) }
                    // Nothing to draw, or a walk. After any other failure the paths that are there stay.
                    is RouteOutcome.Failed ->
                        if (outcome.why == RouteProblem.NOT_FOUND || stopsAll(outcome.why)) mutable.update { it.copy(tiles = null) }
                }
            }
    }

    /** A new place or a dismissal drops every page, even if an answer was still on its way. */
    fun clearSpot() {
        cards.clear()
        closeRoute()
        mutable.update { it.copy(choices = null) }
    }

    /** Move between pages without reloading a preview. A walk uses the local track instead. */
    fun card(pick: RoutePick?) {
        stopWidening()
        holdList()
        val last = now.open ?: now.card
        if (last != null && last.preview != null) cards[last.pick] = last.copy(press = null)
        if (last != null && last.pick == pick) {
            mutable.update { it.copy(card = last.copy(press = null), open = null) }
            return
        }
        opening?.cancel()
        val saved = pick?.let(cards::get)
        mutable.update { it.copy(open = null, choices = null, card = saved ?: pick?.let { page -> OpenRoute(page) }) }
        if (pick != null && saved == null) opening = scope.launch { preview(pick, latest = false) }
    }

    /** Promote even an unfinished request, so a quick second press does not read the route twice. */
    fun expandCard() {
        val page = now.card ?: return
        mutable.update { it.copy(open = page, card = null) }
        val preview = page.preview ?: return
        opening?.cancel()
        opening = scope.launch { details(page.pick, preview) }
    }

    private fun closeRoute() {
        opening?.cancel()
        following?.cancel()
        mutable.update { it.copy(open = null, card = null) }
    }

    private fun fetchPreview(
        pick: RoutePick,
        latest: Boolean,
    ) {
        opening?.cancel()
        mutable.update { it.copy(open = OpenRoute(pick), card = null) }
        opening = scope.launch { preview(pick, latest) }
    }

    private suspend fun preview(
        pick: RoutePick,
        latest: Boolean,
    ) {
        val row = (pick as? RoutePick.Listed)?.row?.takeUnless { latest }
        // A walker's route has a version of its own, and no part of the catalogue's lines.
        val walkers = row?.summary?.communityRevision
        val part = row?.part.takeIf { walkers == null }
        when (val outcome = deps.client.preview(pick.id, walkers ?: revision.takeIf { row != null }, part)) {
            is RouteOutcome.Ok -> {
                val preview = outcome.value
                if (pick is RoutePick.Unlisted && !pick.itself && preview.outings.isNotEmpty()) return leadTo(pick, preview.outings)
                deps.previewed(pick, preview)?.let { return instead(pick, it) }
                val unlisted = pick as? RoutePick.Unlisted
                val section = unlisted?.hit?.part?.takeUnless { latest }
                // A saved part is an index in one preview. Tile sections are looked up by their own ids.
                val saved = unlisted?.followed?.takeIf { it.id == pick.id && it.story?.revision == preview.revision }
                val index = saved?.part?.takeIf { it in preview.parts.indices } ?: preview.pressedPart(section)
                changeOpen(pick) { it.copy(preview = preview, part = index) }
                if (now.open?.pick == pick) details(pick, preview)
            }
            is RouteOutcome.Failed -> {
                // A new publication: the preview is asked for once more, of what the id is now.
                if (outcome.why == RouteProblem.STALE && !latest) return preview(pick, latest = true)
                if (outcome.why == RouteProblem.THROTTLED) holdOff(outcome.waitS)
                if (outcome.why == RouteProblem.NOT_FOUND) {
                    drop(pick.id)
                    deps.lost(pick)?.let { return instead(pick, it) }
                }
                changeOpen(pick) { it.copy(problem = outcome.why) }
            }
        }
    }

    /** Whole geometry and observations are needed only in the open view and may finish independently. */
    private suspend fun details(
        pick: RoutePick,
        preview: RoutePreview,
    ) = coroutineScope {
        if (now.open?.whole == null) {
            launch {
                val whole = deps.client.whole(pick.id, preview.revision)
                changeOpen(pick) {
                    if (whole is RouteOutcome.Ok) it.copy(whole = whole.value, wholeLost = false) else it.copy(wholeLost = true)
                }
            }
        }
        if (now.open?.messages == null) {
            launch {
                val messages = deps.client.messages(preview)
                changeOpen(pick) {
                    if (messages is RouteOutcome.Ok) {
                        it.copy(
                            messages = messages.value,
                            messagesLost = false,
                        )
                    } else {
                        it.copy(messagesLost = true)
                    }
                }
            }
        }
    }

    /** Looks at [id] in the place of what [gone] pressed, under the same name. */
    private suspend fun instead(
        gone: RoutePick,
        id: String,
    ) {
        if (now.open?.pick != gone) return
        val title = (gone as? RoutePick.Unlisted)?.title ?: (gone as? RoutePick.Listed)?.row?.summary?.name
        val favourite = (gone as? RoutePick.Unlisted)?.favourite == true
        val next = RoutePick.Unlisted(id, title, itself = true, favourite = favourite)
        mutable.update { it.copy(open = OpenRoute(next)) }
        preview(next, latest = false)
    }

    private fun changeOpen(
        pick: RoutePick,
        change: (OpenRoute) -> OpenRoute,
    ) = mutable.update { state ->
        when {
            state.open?.pick == pick -> state.copy(open = change(state.open))
            state.card?.pick == pick -> state.copy(card = change(state.card))
            else -> state
        }
    }

    /**
     * The path of a route that is in no list was pressed, and there are reviewed outings of it: the one that is all of it is looked at in
     * its place. Of several, or beside a route of which it is only a part, one chooses.
     */
    private suspend fun leadTo(
        route: RoutePick.Unlisted,
        outings: List<RouteOuting>,
    ) {
        val ways = outings.map { RoutePick.Unlisted(it.id, route.title, outing = it) }
        val choices = if (outings.any { it.coversRoute }) ways else listOf(route.copy(itself = true)) + ways
        if (choices.size > 1) return mutable.update { it.copy(open = null, choices = choices) }
        val only = choices.single()
        mutable.update { it.copy(open = OpenRoute(only)) }
        preview(only, latest = false)
    }

    /** The route is not in the catalogue any more: it goes from the lists, and what is open says so. */
    private fun drop(id: String) =
        mutable.update { state ->
            val row = state.rows?.firstOrNull { it.id == id }
            state.copy(
                rows = state.rows?.filterNot { it.id == id },
                total = state.total?.let { if (row != null) it - 1 else it },
                inArea = state.inArea?.let { if (row != null && row.awayM == null) it - 1 else it },
                choices = state.choices?.filterNot { it.id == id }?.takeIf { it.isNotEmpty() },
            )
        }

    companion object {
        /** The longest name the server takes, in characters. */
        const val TEXT_MAX = 80

        /** Few rows first, so that a list is on the screen soon, then many, as every answer does the whole search again. */
        const val FIRST_ROWS = 50
        const val MORE_ROWS = 1000

        /** After a letter of the name, and after a press in the sheet of activities. */
        const val TYPING_MS = 300L
        const val COALESCE_MS = 500L

        /** The map is left at rest this long before it is looked at, and two searches of its moves are this far apart. */
        const val SETTLE_MS = 300L
        const val APART_MS = 1000L

        /** How long an answer is waited for before the list says that it is searching. */
        const val LATE_MS = 500L

        /** How long the map stands still, after a move, before the rest of a long answer is asked for. */
        const val STILL_MS = 1000L
        private const val STILL_STEP_MS = 100L
        private const val SECOND_MS = 1000L
    }
}
