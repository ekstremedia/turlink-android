package no.turlink.app.ui.map

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** How the map's height is shared: no pane is given what another stands on. */
class FootRoomTest {
    private val none = OnMap(card = 0.dp, tools = 180.dp, credits = 30.dp, strip = 0.dp, pair = 0.dp)

    private fun room(
        standing: OnMap = none,
        area: Dp = 600.dp,
        low: Boolean = false,
        beside: Boolean = false,
        leaving: Dp = 0.dp,
    ) = FootRoom(area, standing, screen = 800.dp, low = low, beside = beside, leaving = leaving)

    @Test
    fun draggingToTitleOnlyPreservesTheOpenRouteAndBackTarget() {
        val detail = RouteView.List.open()
        val drag = SheetDrag()
        drag.move(100.dp)
        val small = detail.height(drag.finish(detail.level))
        assertEquals(FinderLevel.SMALL, small.level)
        assertEquals(96.dp, room().sheetHeight(MapUi(routesView = small)))
        assertEquals(RouteView.List, small.back())
        assertEquals(detail, small.height(small.level.press()))
        drag.move(40.dp)
        assertEquals(small.level, drag.finish(small.level))
        drag.move((-80).dp)
        assertEquals(detail.level, drag.finish(small.level))
        drag.move((-100).dp)
        assertEquals(FinderLevel.FULL, drag.finish(detail.level))
        drag.move(40.dp)
        drag.reset()
        assertEquals(detail.level, drag.finish(detail.level))
    }

    @Test
    fun largeTypeMakesRoomForTheStackedFollowButtonButKeepsTheTitleStop() {
        val view = RouteView.Map.open()
        val ui = MapUi(routesView = view)
        val space = room()
        assertTrue(space.sheetHeight(ui, 2f) >= space.sheetHeight(ui) + 60.dp)
        assertEquals(TitleHeight, space.sheetHeight(ui.copy(routesView = view.height(FinderLevel.SMALL)), 2f))
        assertTrue(space.sheetHeight(ui, 2f) <= space.finder)
    }

    @Test
    fun selectedRouteStartsBelowHalfTheMapAndCanExpandInOneStep() {
        val detail = MapUi(routesView = RouteView.Map.open())
        val space = room()
        assertTrue(space.sheetHeight(detail) < space.area / 2)
        assertTrue(space.sheetHeight(detail) < space.sheetHeight(MapUi(routesView = RouteView.List)))
        val full = detail.copy(routesView = detail.routesView.height(true))
        assertTrue(space.sheetHeight(full) > space.sheetHeight(detail))
        assertEquals(space.sheetHeight(detail), space.sheetHeight(full.copy(routesView = full.routesView.back())))
    }

    @Test
    fun `both full sheets leave space for the complete credits touch target`() {
        val list = MapUi(routesView = RouteView.List, finderLevel = FinderLevel.FULL)
        val details = MapUi(routesView = RouteView.Map.open().height(true))
        for (ui in listOf(list, details)) {
            assertTrue(room().area - FootMargin - room().sheetHeight(ui) >= 48.dp)
        }
    }

    @Test
    fun `a pane at the foot gets what the tools, the credits, the strip, the bar's sheet and the gaps leave`() {
        assertEquals(600.dp - 180.dp - 30.dp - FootGaps, room().foot)
        assertEquals(700.dp - 180.dp - 30.dp - 90.dp - 100.dp - FootGaps, room(none.copy(strip = 90.dp, pair = 100.dp), area = 700.dp).foot)
    }

    @Test
    fun `it is under the higher of the card and the tools, and beside both on a low and wide screen`() {
        assertEquals(600.dp - 180.dp - 30.dp - FootGaps, room(none.copy(card = 120.dp)).foot)
        assertEquals(600.dp - 220.dp - 30.dp - FootGaps, room(none.copy(card = 220.dp)).foot)
        assertEquals(600.dp - 30.dp - FootGaps, room(none.copy(card = 220.dp), beside = true).foot)
    }

    @Test
    fun `the forecast's sheet leaves the tools or a taller strip in view, and takes the bar's room as the bar leaves`() {
        assertEquals(600.dp - 200.dp - FootMargin, room().forecast)
        assertEquals(664.dp - 200.dp - FootMargin, room(leaving = 64.dp).forecast)
        assertEquals(600.dp - 270.dp - FootMargin, room(none.copy(strip = 220.dp)).forecast)
        assertTrue("a low screen keeps a strip of the map", room(low = true).forecast > room().forecast)
    }

    @Test
    fun `where the foot could reach the tools it ends short of them, and does not go to and fro at the limit`() {
        val least = none.copy(tools = 0.dp)
        assertTrue(room(least, area = 259.dp).meetsTools(1f, did = false))
        assertFalse(room(least, area = 260.dp).meetsTools(1f, did = false))
        assertTrue("larger text is higher", room(least, area = 260.dp).meetsTools(1.5f, did = false))
        assertTrue(
            "an open box, the radar's strip and a note are higher",
            room(least.copy(credits = 220.dp), area = 335.dp).meetsTools(1f, did = false),
        )
        // Short of them its words wrap to more lines, and alone that must not decide it anew.
        assertTrue(room(least, area = 300.dp).meetsTools(1f, did = true))
        assertFalse(room(least, area = 310.dp).meetsTools(1f, did = true))
    }

    @Test
    fun `a wide screen's pane ends over whatever stands at the foot`() {
        assertEquals(600.dp - 24.dp - 30.dp - 8.dp, room().paneOver(560.dp))
        assertEquals("over a note there", 400.dp - 12.dp - 8.dp, room().paneOver(400.dp))
    }

    @Test
    fun `the layers panel ends over the credits, and over no more of an open box than leaves it something`() {
        assertEquals(30.dp + 8.dp + FootMargin, room().underLayers(10.dp))
        assertEquals(
            "an open box on a low map",
            260.dp - 10.dp - FOOT_LEAST,
            room(none.copy(credits = 200.dp), area = 260.dp).underLayers(10.dp),
        )
    }

    @Test
    fun `however little is left each gets enough to scroll in`() {
        val low = room(none.copy(card = 200.dp, strip = 90.dp, pair = 150.dp), area = 240.dp)
        listOf(low.foot, low.list, low.finder, low.pairSheet, low.forecast).forEach { assertTrue("$it", it >= FOOT_LEAST) }
        assertEquals("over a note", PANE_LEAST, low.paneOver(90.dp))
    }
}
