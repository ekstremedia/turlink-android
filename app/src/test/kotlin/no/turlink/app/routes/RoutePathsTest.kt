package no.turlink.app.routes

import no.turlink.app.trips.Box
import no.turlink.app.trips.LonLatPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which routes the map draws and how, and which ones a press means. */
class RoutePathsTest {
    private val further = LonLatPoint(10.12, 60.06)

    private fun row(
        id: String,
        bounds: Box = Box(10.0, 60.0, 10.2, 60.1),
        change: (RouteSummary) -> RouteSummary = { it },
    ) = RouteRow(
        change(
            RouteSummary(
                id = id,
                outing = false,
                label = RouteLabel.NAMED,
                name = id,
                activity = RouteActivity.WALKING,
                gradeState = "ungraded",
                shape = RouteShape.LINE,
                sections = 1,
                bounds = bounds,
                follow = true,
            ),
        ),
        startsInside = false,
        marker = LonLatPoint(10.1, 60.05),
        part = 0,
        drawing = emptyList(),
        awayM = null,
    )

    private fun found(
        named: Boolean,
        vararg rows: RouteRow,
    ) = RouteFinderState(rows = rows.toList(), asked = RouteFinderState.Asked(if (named) "sti" else "", listOf(RouteActivity.WALKING)))

    private fun dots(paths: RoutePaths) = paths.dots.map { it.id }

    @Test
    fun `a path that can be seen has no dot, and one too small to see has`() {
        val small = row("small", Box(10.0, 60.0, 10.0001, 60.0001))
        assertEquals(listOf("small"), dots(RoutePaths.of(found(named = false, row("a"), small), near = true, metresPerDp = 10.0)))
    }

    @Test
    fun `a place a walker wrote of is on the map while the route's panel is open, a danger as one`() {
        val there = LonLatPoint(10.1, 60.05)

        fun written(
            kind: RouteMessage.Kind,
            at: LonLatPoint?,
        ) = RouteMessage(kind, "Noe", "2026-12-20", at)
        val messages =
            listOf(
                written(RouteMessage.Kind.DANGER, there),
                written(RouteMessage.Kind.INFO, null),
                written(RouteMessage.Kind.OBSTRUCTION, further),
            )
        val state = found(named = false).copy(open = OpenRoute(RoutePick.Listed(row("a")), messages = messages))
        val pins = listOf(RoutePin(there, RoutePin.Kind.DANGER, "report-0"), RoutePin(further, RoutePin.Kind.CAUTION, "report-2"))
        assertEquals(pins, RoutePaths.of(state, near = true, metresPerDp = 10.0).pins)
        val favourite = state.copy(open = state.open!!.copy(pick = RoutePick.Unlisted("a", itself = true, favourite = true)))
        assertEquals("a favourite's too", pins, RoutePaths.of(favourite, near = true, metresPerDp = 10.0).pins)
        val dismissed = RoutePaths.of(state, near = true, metresPerDp = 10.0, selectedOnly = true)
        assertEquals("the line alone stays when the panel is closed", emptyList<RoutePin>(), dismissed.pins)
    }

    @Test
    fun `the place marked for a report is on the map with its own route alone, and only while the panel is open`() {
        val open = OpenRoute(RoutePick.Unlisted("a", "A", itself = true), preview = RoutesJson.preview(previewBody(routeBody("a"))))
        val own = ReportPin(open.preview!!.version, LonLatPoint(10.0, 60.0))

        fun pins(
            of: OpenRoute?,
            pin: ReportPin?,
            selectedOnly: Boolean = false,
        ) = RoutePaths.of(found(named = false).copy(open = of), true, 10.0, selectedOnly, pin).pins
        assertEquals(listOf(RoutePin(own.at, RoutePin.Kind.OWN)), pins(open, own))
        assertEquals(emptyList<RoutePin>(), pins(open, null))
        assertEquals("another version", emptyList<RoutePin>(), pins(open, own.copy(of = own.of.copy(revision = "old"))))
        assertEquals("the panel is closed", emptyList<RoutePin>(), pins(open, own, selectedOnly = true))
        assertEquals("the list is on show", emptyList<RoutePin>(), pins(null, own))
    }

    @Test
    fun `an outing along a part of its route has a dot, and one that is all of it has the path`() {
        val part = row("part") { it.copy(outing = true, routeId = "r1") }
        val all = row("all") { it.copy(outing = true, routeId = "r2", coversRoute = true) }
        val paths = RoutePaths.of(found(named = true, part, all), near = true, metresPerDp = 10.0)
        assertEquals(listOf("part"), dots(paths))
        assertEquals("the path in front is the route's", setOf("r1", "r2"), paths.front)
    }

    private val trail = listOf(LonLatPoint(10.0, 60.0), further, LonLatPoint(10.2, 60.1))

    private fun walkers(
        id: String,
        activity: RouteActivity = RouteActivity.WALKING,
        bounds: Box = Box(10.0, 60.0, 10.2, 60.1),
    ) = row(id, bounds) { it.copy(outing = true, routeId = id, activity = activity, communityRevision = "41") }.copy(walkerPath = trail)

    private fun lines(paths: RoutePaths) = paths.walkers.map { it.id }

    @Test
    fun `a walker's route is drawn from its row, as no tile has it, and needs no dot`() {
        val paths = RoutePaths.of(found(named = false, walkers("w"), row("a")), near = true, metresPerDp = 10.0)
        assertEquals(listOf(WalkerPath("w", "w", RouteActivity.WALKING, trail)), paths.walkers)
        assertEquals(emptyList<String>(), dots(paths))
        val small = walkers("small", bounds = Box(10.0, 60.0, 10.0001, 60.0001))
        assertEquals("one too small to see", listOf("small"), dots(RoutePaths.of(found(named = false, small), true, 10.0)))
        assertEquals("too far out for a line", listOf("w"), dots(RoutePaths.of(found(named = true, walkers("w")), false, 200.0)))
    }

    @Test
    fun `selecting a route leaves the other paths visible and selectable`() {
        val state = found(named = false, walkers("w"), walkers("ski", RouteActivity.SKIING), walkers("open"))
        assertEquals(listOf("w", "open"), lines(RoutePaths.of(state, near = true, metresPerDp = 10.0)))
        assertEquals(listOf("ski"), lines(RoutePaths.of(state.copy(activities = listOf(RouteActivity.SKIING)), true, 10.0)))

        val coming = state.copy(open = OpenRoute(RoutePick.Listed(walkers("open"))))
        val come = coming.copy(open = coming.open!!.copy(preview = RoutesJson.preview(walkerPreviewBody("open"))))
        for (selected in listOf(coming, come)) {
            val paths = RoutePaths.of(selected, near = true, metresPerDp = 10.0)
            assertTrue(paths.open)
            assertEquals(listOf("w", "open"), lines(paths))
            assertTrue(paths.dots.isEmpty())
            assertTrue(paths.near)
            assertTrue(paths.front.isEmpty())
        }
        assertEquals(come.open!!.lines, RoutePaths.of(come, true, 10.0).chosen)
        assertEquals(listOf("w", "open"), lines(RoutePaths.of(come.copy(open = null), true, 10.0)))
    }

    @Test
    fun `only a single open line has two white end marks`() {
        val base = requireNotNull(RoutesJson.preview(walkerPreviewBody("open")))
        val line = listOf(row("open").marker, further)

        fun ends(
            shape: RouteShape,
            points: List<LonLatPoint>,
        ): List<LonLatPoint> {
            val preview = base.copy(summary = base.summary.copy(shape = shape, finish = null), lines = listOf(points))
            val selected = OpenRoute(RoutePick.Listed(walkers("open")), preview = preview)
            return RoutePaths.of(found(false).copy(open = selected), true, 10.0).ends
        }
        assertEquals(line, ends(RouteShape.LINE, line))
        assertTrue(ends(RouteShape.LOOP, line).isEmpty())
        assertTrue(ends(RouteShape.LINE, line + line.first()).isEmpty())
    }

    @Test
    fun `a favourite and a route that is left on the map stand without the walkers' lines`() {
        val state = found(named = false, walkers("w"))
        val preview = RoutesJson.preview(walkerPreviewBody("kept"))
        val favourite = state.copy(open = OpenRoute(RoutePick.Unlisted("kept", itself = true, favourite = true), preview = preview))
        assertEquals(emptyList<String>(), lines(RoutePaths.of(favourite, true, 10.0)))
        val left = state.copy(open = OpenRoute(RoutePick.Unlisted("kept", itself = true), preview = preview))
        assertEquals(emptyList<String>(), lines(RoutePaths.of(left, true, 10.0, selectedOnly = true)))
    }

    @Test
    fun `there are paths to zoom in to where there are tiles or a walker's line`() {
        assertFalse(found(named = false).hasPaths)
        assertFalse(found(named = false, row("a")).hasPaths)
        assertTrue(found(named = false, row("a"), walkers("w")).hasPaths)
        assertTrue(found(named = false).copy(tiles = RouteTiles("https://turlink.no/x", 7, 14)).hasPaths)
    }

    @Test
    fun `too far out only what a name search found is on the map`() {
        assertEquals(emptyList<String>(), dots(RoutePaths.of(found(named = false, row("a")), near = false, metresPerDp = 200.0)))
        assertEquals(listOf("a"), dots(RoutePaths.of(found(named = true, row("a")), near = false, metresPerDp = 200.0)))
    }

    @Test
    fun `a name with no matches filters every path only until leaving the public tab`() {
        val state = found(named = true).copy(tiles = RouteTiles("https://turlink.no/x", 6, 12))
        val listed = RoutePaths.of(state, near = true, metresPerDp = 10.0)
        assertTrue(listed.filtering)
        assertTrue(listed.front.isEmpty())
        val map = RoutePaths.of(state, near = true, metresPerDp = 10.0, listed = false)
        assertFalse(map.filtering)
        assertEquals(state.tiles, map.tiles)
    }

    @Test
    fun `today's line and a new tile identify the same route without confusing position and section`() {
        val old = mapOf("name" to "Stien", "activity" to "walking")
        val first = tileHit("a", 2.0, old::get)
        assertEquals(PathHit("a", 2.0, name = "Stien", activity = "walking"), first)
        val current = old + mapOf("part" to "1.0", "position" to "6", "parts" to "9", "length_m" to "4210", "grade" to "easy")
        assertEquals(first.copy(part = 1, position = 6, parts = 9, lengthM = 4210.0, grade = "easy"), tileHit("a", 2.0, current::get))
    }

    private fun ids(vararg hits: PathHit) = PathHits.meant(hits.toList()).map { it.id }

    @Test
    fun `a press means the nearest and those that share its trail there`() {
        assertEquals(listOf("a", "b"), ids(PathHit("b", 6.0, "B"), PathHit("a", 4.0, "A"), PathHit("c", 9.0, "C"), PathHit("a", 12.0, "A")))
        assertEquals(listOf("a"), ids(PathHit("a", 18.0, "A")))
        assertEquals(emptyList<String>(), ids(PathHit("a", 18.1, "A")))
        assertEquals("a dot is small, so it is reached from farther", listOf("d"), ids(PathHit("d", 19.0, dot = true)))
    }

    @Test
    fun `on the same ground a named route goes before a path without a name`() {
        assertEquals(listOf("named", "nameless"), ids(PathHit("nameless", 3.0), PathHit("named", 3.3, "Stien")))
    }

    @Test
    fun `the distance is to the line and not to its places`() {
        val line = listOf(0.0 to 0.0, 100.0 to 0.0)
        assertEquals(5.0, PathHits.distance(50.0, 5.0, line), 1e-9)
        assertEquals(5.0, PathHits.distance(103.0, 4.0, line), 1e-9)
        assertTrue(PathHits.distance(1.0, 1.0, emptyList()).isInfinite())
    }

    @Test
    fun `a favourite keeps the map routes without the filters or dots of the public list`() {
        val small = row("small", Box(10.0, 60.0, 10.0001, 60.0001))
        val kept = OpenRoute(RoutePick.Unlisted("kept", "Toppturen", itself = true, favourite = true))
        val paths = RoutePaths.of(found(named = true, small).copy(open = kept), near = true, metresPerDp = 10.0)
        assertTrue(paths.open)
        assertNull(paths.tiles)
        assertTrue(paths.near)
        assertEquals(emptySet<String>(), paths.front)
        assertEquals(emptyList<String>(), dots(paths))
    }
}
