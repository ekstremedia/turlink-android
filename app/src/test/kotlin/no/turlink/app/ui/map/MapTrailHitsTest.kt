package no.turlink.app.ui.map

import no.turlink.app.routes.OpenRoute
import no.turlink.app.routes.PathHit
import no.turlink.app.routes.RoutePart
import no.turlink.app.routes.RoutePaths
import no.turlink.app.routes.RoutePick
import no.turlink.app.routes.RouteShape
import no.turlink.app.routes.RouteTiles
import no.turlink.app.routes.RoutesJson
import no.turlink.app.routes.previewBody
import no.turlink.app.routes.routeBody
import no.turlink.app.trips.Box
import no.turlink.app.trips.HeatState
import no.turlink.app.trips.HeatStatus
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.trips.TracksView
import no.turlink.app.trips.TripsJson
import no.turlink.app.trips.heatJson
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** R30 and R39. The chosen overlay and a refreshed heat viewport are independent of a page's identity. */
class MapTrailHitsTest {
    private val noTracks = TracksView(emptyList(), emptyList(), emptyList())
    private val place = LonLatPoint(10.05, 60.05)
    private val heat = TripsJson.heat(JSONObject(heatJson()))!!.single()
    private val walk = Trail.Walk(heat.walks.single(), 1.0, fromHeat = true)
    private val tile = PathHit("path", 0.0, part = 3, parts = 5, position = 2)

    private fun drawn(card: PathHit? = null): RouteHitResolver {
        val preview = RoutesJson.preview(previewBody(routeBody("path")))!!
        val first = RoutePart(3, RouteShape.LINE, 900.0, null, null, true, null, preview.lines, position = 2)
        val second = first.copy(section = 4, lengthM = 600.0, position = 1)
        val route =
            OpenRoute(
                RoutePick.Unlisted(tile.id, hit = card),
                preview.copy(summary = preview.summary.copy(sections = 5), parts = listOf(first, second)),
                part = 0,
            )
        return RouteHitResolver(route, card)
    }

    @Test
    fun aRowOnlyRaisesItsOwnPartAndLeavesTheSearchUntouched() {
        val paths = RoutePaths(RouteTiles("local", 5, 14), emptyList(), near = true, front = setOf("a", "b"), filtering = true)
        val item = Trail.Public(tile)
        assertEquals(item, item.forMap(paths, noTracks, null))
        val raised = paths.isolate(item)
        assertEquals("path", raised.selectedId)
        assertEquals(3, raised.part)
        assertEquals(emptySet<String>(), raised.front)
        assertEquals(true, raised.filtering)
        assertEquals(setOf("a", "b"), paths.front)
        assertNull(item.copy(walker = true).forMap(paths, noTracks, null))
        assertNull(item.forMap(null, noTracks, null))
    }

    @Test
    fun holdingASectionHidesThePreviousCourseAndPreservesGaps() {
        val preview = RoutesJson.preview(previewBody(routeBody("path")))!!
        val route = OpenRoute(RoutePick.Unlisted("path"), preview)
        val paths = RoutePaths(null, emptyList(), near = true, course = checkNotNull(route.course), open = true)
        val lines = preview.lines + preview.lines.map { it.reversed() }
        val raised = paths.isolate(Trail.Public(tile, partLines = lines))
        assertNull(raised.course)
        assertEquals(lines, raised.chosen.map { it.second })
        assertEquals(route.course, paths.course)
    }

    @Test
    fun aSavedWalkUsesOnlyTheGeometryOfThatWalk() {
        val saved = walk.copy(row = walk.row.copy(lines = null), fromHeat = false)
        val lines = listOf(listOf(place, place.copy(lat = place.lat + 0.01)))
        val tracks = TracksView(lines + lines, listOf("other", saved.row.uuid), emptyList())
        assertNull(saved.forMap(null, noTracks, null))
        assertEquals(lines, (saved.forMap(null, tracks, null) as Trail.Walk).row.lines)
        val found = trailsHere(listOf(saved, walk.copy(dp = 2.0), Trail.Public(tile)))
        assertEquals(2, found.size)
        assertEquals(RouteView.Step.CARD, RouteView.Map.press(found, place).step)
    }

    @Test
    fun unrelatedAnswersKeepHoverWhileHiddenAndReplacedLinesLoseIt() {
        val paths = RoutePaths(RouteTiles("test", 6, 12), emptyList(), near = true)
        val route = Trail.Public(tile)
        val public = TrailHover(route, paths)
        val empty = TracksView(emptyList(), emptyList(), emptyList())
        val before = HeatWalks(emptyList())
        val after = HeatWalks(listOf(heat))
        assertEquals(route, public.visible(paths, empty, before))
        assertEquals(route, public.visible(paths, empty, after))
        assertNull(public.visible(null, empty, after))
        assertNull(public.visible(paths.copy(filtering = true), empty, after))
        assertNull(public.visible(paths.copy(tiles = null), empty, after))

        val lines = listOf(listOf(place))
        val own = walk.copy(row = walk.row.copy(lines = lines), fromHeat = false)
        val track = TrailHover(own, paths)
        val tracks = TracksView(lines, lines.map { walk.row.uuid }, emptyList())
        assertEquals(own, track.visible(null, tracks, after))
        assertNull(track.visible(paths, empty, after))

        val hot = TrailHover(walk, null)
        assertEquals(walk, hot.visible(paths, tracks, after))
        assertNull(hot.visible(paths, tracks, before))
        val changed = heat.copy(walks = listOf(walk.row.copy(lines = listOf(listOf(place)))))
        assertNull(hot.visible(paths, tracks, HeatWalks(listOf(changed))))
    }

    @Test
    fun pressingANearbyPartUsesItsGeometryIdAndItsOwnNumber() {
        val layer = drawn(tile)
        val hits = layer.paths(listOf(layer.hit(0, 2.0)!!, layer.hit(1, 1.0)!!), reach = 18.0)
        val card = RouteView.Map.press(listOf(Trail.Public(tile)), place)
        val next = card.press(trailsHere(hits.map { Trail.Public(it) }), place)
        assertEquals(RouteView.Step.OPEN, next.step)
        val part = (next.current as Trail.Public).hit
        assertEquals(4, part.part)
        assertEquals(1, part.position)
        assertEquals(600.0, part.lengthM!!, 0.0)
        val nearerFirst = listOf(Trail.Public(layer.hit(0, 1.0)!!), Trail.Public(layer.hit(1, 2.0)!!))
        assertEquals(3, (trailsHere(nearerFirst).single() as Trail.Public).hit.part)
        assertNull(layer.hit(9, 1.0))
    }

    @Test
    fun onlyTheNearestRenderedLineCanChangeAnOpenPart() {
        val layer = drawn()
        val hit = Trail.Public(layer.hit(1, 2.0)!!)
        val other = Trail.Public(PathHit("another", 1.0))
        assertNull(layer.nearestPart(trailsHere(listOf(hit, walk))))
        assertNull(layer.nearestPart(trailsHere(listOf(hit, other))))
        assertEquals(1, layer.nearestPart(trailsHere(listOf(Trail.Public(layer.hit(0, 3.0)!!), hit))))
        val far = listOf(Trail.Public(layer.hit(1, 9.1)!!))
        assertNull(layer.nearestPart(trailsHere(far, reach = 9.0)))
        assertEquals(1, layer.nearestPart(trailsHere(far, reach = 18.0)))
    }

    @Test
    fun theOldUnnumberedTileBeneathASectionCannotReopenTheWrongPart() {
        val legacy = PathHit("path", 1.0)
        val layer = drawn(legacy)
        val here = RouteView.Map.press(listOf(Trail.Public(legacy)), place)

        fun press(index: Int): RouteView {
            val hits = layer.paths(listOf(legacy, layer.hit(index, 1.0)!!), 18.0)
            return here.press(hits.map { Trail.Public(it) }, place)
        }
        assertEquals(here.open(), press(0))
        assertEquals(4, (press(1).current as Trail.Public).hit.part)
        assertNull(drawn(legacy.copy(parts = 51)).hit(0, 1.0)!!.part)
    }

    @Test
    fun panningAcrossHeatBoxesAndRetryingKeepsTheCardButAnAuthoritativeRemovalDoesNot() {
        val card = RouteView.Map.press(listOf(walk.copy(row = walk.row.copy(owner = "Ada"))), place)
        val away = HeatState(HeatStatus.READY, emptyList(), confirmed = Box(12.0, 62.0, 12.2, 62.1))
        val here = away.copy(confirmed = Box(10.0, 60.0, 10.2, 60.2))
        assertEquals(card, card.onLayers(noTracks, away, true))
        assertEquals(card, card.open().onLayers(noTracks, away, true).back())
        assertEquals(card, card.onLayers(noTracks, HeatState(HeatStatus.FAILED), true))
        assertEquals(RouteView.Map, card.onLayers(noTracks, here, true))
        assertEquals(RouteView.Map, card.onLayers(noTracks, null, true))
        assertEquals(RouteView.Map, card.onLayers(noTracks, HeatState(), true))
        assertEquals(RouteView.Map, card.open().onLayers(noTracks, here, true).back())
    }

    @Test
    fun refreshedHeatRowsReplaceTheOldSharedCutAndDoNotKeepAnUnrelatedTrack() {
        val shared = walk.row.copy(owner = "Ada")
        val card =
            RouteView.Map.press(
                listOf(walk.copy(row = shared), walk.copy(row = walk.row.copy(uuid = "own"), fromHeat = false)),
                place,
            )
        val cut = shared.copy(lines = listOf(listOf(place)))
        val now = HeatState(HeatStatus.READY, listOf(heat.copy(walks = listOf(cut))), friends = true)
        assertEquals(cut, (card.onLayers(noTracks, now, true).pages.single() as Trail.Walk).row)
    }
}
