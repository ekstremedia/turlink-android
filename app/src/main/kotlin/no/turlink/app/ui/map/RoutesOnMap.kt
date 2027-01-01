package no.turlink.app.ui.map

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import no.turlink.app.map.Fit
import no.turlink.app.map.FitTarget
import no.turlink.app.recording.LatLon
import no.turlink.app.routes.MarkedRoute
import no.turlink.app.routes.PathHit
import no.turlink.app.routes.RouteAreas
import no.turlink.app.routes.RouteClient
import no.turlink.app.routes.RouteFinder
import no.turlink.app.routes.RouteFinderDeps
import no.turlink.app.routes.RouteFinderState
import no.turlink.app.routes.RoutePick
import no.turlink.app.routes.RoutePreview
import no.turlink.app.routes.RouteStart
import no.turlink.app.routes.RouteWords
import no.turlink.app.trips.Box
import no.turlink.app.trips.Boxes
import no.turlink.app.trips.LonLatPoint
import kotlin.math.max

/**
 * The finder's public view on this map ("Turruter"): what [RouteFinder] reads of the map, and the camera for a route that is looked at. The
 * map comes to it, and goes back to where it was with Back, unless the person has moved it meanwhile.
 */
class RoutesOnMap(
    private val scope: CoroutineScope,
    client: RouteClient,
    position: () -> LonLatPoint?,
    follow: suspend (RouteStart) -> Unit,
    followed: () -> Boolean,
    private val words: () -> RouteWords,
    /** What the favourites make of what is looked at (R51, [RouteFinderDeps.previewed] and [RouteFinderDeps.lost]). */
    previewed: suspend (RoutePick, RoutePreview) -> String? = { _, _ -> null },
    lost: suspend (RoutePick) -> String? = { null },
    private val camera: () -> CameraInfo?,
    private val move: (MapCommand) -> Unit,
    /** The map goes to a route. True where it was still to go to the first position, which the route holds back. */
    private val holds: () -> Boolean = { false },
    /** Back has taken the map to where it still was to go to the first position, which may have it now. */
    private val letsGo: () -> Unit = {},
    clock: () -> Long,
) {
    /** The ground the map shows over the panel, as it last came to rest. In memory only, like the camera. */
    private var ground: Box? = null

    /** Where the camera was before a route was looked at, as long as nothing else has moved it. */
    private var before: CameraInfo? = null

    /** The ground seen there. With Back the map is on its way to it, and what it shows meanwhile is not to be searched. */
    private var groundBefore: Box? = null

    /** [before] is where the map opened, and nobody's choice. */
    private var unchosen = false

    val finder =
        RouteFinder(
            object : RouteFinderDeps {
                override val client = client

                override fun view() = ground

                override fun stepOut(): Boolean {
                    val now = camera() ?: return false
                    if (now.atMin) return false
                    move(MapCommand.ZoomTo(max(now.zoom - 1, MapDefaults.MIN_ZOOM), aboutVisible = true))
                    return true
                }

                override fun position() = position()

                override suspend fun follow(start: RouteStart) = follow(start)

                override fun followed() = followed()

                override fun askedText(text: String) = words().askedText(text)

                override fun now() = clock()

                override suspend fun previewed(
                    pick: RoutePick,
                    preview: RoutePreview,
                ) = previewed(pick, preview)

                override suspend fun lost(pick: RoutePick) = lost(pick)
            },
            scope,
        )
    val state: StateFlow<RouteFinderState> get() = finder.state

    init {
        scope.launch {
            state.map { it.open?.let { open -> Triple(open.pick.id, open.part, open.bounds) } }.distinctUntilChanged().collect { shown ->
                if (shown == null) {
                    linked = null
                    goBack()
                } else {
                    if (shown.first != linked || shown.second != null) linked = null
                    val bounds = shown.third ?: return@collect
                    // A route that a link names is drawn where the link's own camera looks at it: that one is not framed.
                    if (linked == null) frame(bounds) else linked = null
                }
            }
        }
    }

    /** The route a view link names, until its preview has come. */
    private var linked: String? = null

    /** About the trip and view links keep the current camera and open details without a list. */
    fun preview(
        id: String,
        followed: MarkedRoute? = null,
    ) {
        framed = false
        linked = id
        finder.select(RoutePick.Unlisted(id, itself = true, followed = followed))
    }

    /** The route of a link that names no view: the map goes to it, as to one of the list. */
    fun previewFramed(id: String) {
        linked = null
        finder.select(RoutePick.Unlisted(id, itself = true))
    }

    /** A view link without a route: the preview that is open goes, and the map stays where the link takes it. */
    fun closePreview() {
        movedElsewhere()
        while (state.value.open != null) finder.back()
    }

    /** The finder is being opened: its panel covers another part of the map, so what the map showed over it is not known yet. */
    fun opening() {
        ground = null
    }

    fun groundSeen(box: Box) {
        ground = box
        finder.viewChanged()
    }

    /** The camera went somewhere for another reason than a route: it is left there. */
    fun movedElsewhere() {
        cancelPageFit()
        finder.stopWidening()
        before = null
        if (state.value.open != null) stays = true
    }

    private var pageFit: Job? = null

    /** An explicit page turn fits the displayed section. The initial card and transient previews stay put. */
    internal fun fitPage(trail: Trail) {
        cancelPageFit()
        if (trail is Trail.Walk) {
            Boxes.boundsOf(trail.row.lines.orEmpty())?.let { moveToBounds(it, own = false, onlyIfOutside = true) }
            return
        }
        val pick = state.value.card?.pick ?: return
        pageFit =
            scope.launch {
                val page = state.first { it.card?.pick != pick || !it.card.loading }.card
                if (page?.pick == pick) page.bounds?.let { moveToBounds(it, own = false, onlyIfOutside = true) }
            }
    }

    /** A late preview must not override a gesture, a new press or a closed card. */
    internal fun cancelPageFit() {
        pageFit?.cancel()
        pageFit = null
    }

    /** The person moved the map while a route was looked at. */
    private var stays = false

    // A view link owns its camera. Only a route we framed ourselves follows a change of window size.
    private var framed = false

    /** Fit again without replacing the view saved for Back. */
    fun refit() {
        if (framed) {
            state.value.open
                ?.bounds
                ?.let { moveToBounds(it, own = true) }
        }
    }

    private fun frame(bounds: Box) {
        framed = true
        val held = holds()
        if (before == null && !stays) {
            before = camera()
            groundBefore = ground
            unchosen = held
        }
        moveToBounds(bounds, own = false)
    }

    private fun moveToBounds(
        bounds: Box,
        own: Boolean,
        onlyIfOutside: Boolean = false,
    ) {
        val corners = listOf(LatLon(bounds.south, bounds.west), LatLon(bounds.north, bounds.east))
        move(MapCommand.Fit(FitTarget(corners, Fit.MAX_ZOOM), own = own, onlyIfOutside = onlyIfOutside))
    }

    private fun goBack() {
        framed = false
        val to = before
        before = null
        stays = false
        if (to == null) return
        ground = groundBefore
        move(MapCommand.Show(to))
        if (unchosen) letsGo()
    }

    /** A single point is framed in the unobscured part of the map, never behind the preview. */
    internal fun locate(at: LonLatPoint) {
        val zoom = max(Fit.MAX_ZOOM, camera()?.zoom ?: Fit.MAX_ZOOM)
        move(MapCommand.Link(LinkPlace(LatLon(at.lat, at.lon), zoom, camera()?.bearing ?: 0.0)))
    }

    /** Routes were pressed on the map, the nearest first. */
    fun press(hits: List<PathHit>) {
        val words = words()
        finder.press(hits.map { RoutePick.Unlisted(it.id, words.titleOnMap(it.name, it.number, it.activity, it.boat, it.place)) })
    }

    /** "Zoom in to see the routes": to where they show and the server has tiles. A walker's line needs none. */
    fun zoomIn() {
        finder.stopWidening()
        val lat = camera()?.centre?.lat ?: return
        val least =
            state.value.tiles
                ?.minZoom
                ?.toDouble() ?: 0.0
        move(MapCommand.ZoomTo(max(RouteAreas.farZoom(lat) + JUST_NEARER, least)))
    }

    companion object {
        private const val JUST_NEARER = 0.05

        /** Whether [camera] is near enough for the paths to be read. */
        fun near(camera: CameraInfo?): Boolean = camera != null && camera.zoom > RouteAreas.farZoom(camera.centre.lat)
    }
}
