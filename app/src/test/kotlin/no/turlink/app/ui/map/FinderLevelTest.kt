package no.turlink.app.ui.map

import no.turlink.app.routes.RouteActivity
import no.turlink.app.routes.RoutePaths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Only dragging down or moving the map can collapse a half-open finder. */
class FinderLevelTest {
    @Test
    fun `a name in favourites can match a saved skiing route while the public list is set to walking`() {
        val paths = RoutePaths(null, listOf(RouteActivity.WALKING), near = true)
        val saved = FinderFilter(favourites = setOf("ski"), searching = true).paths(paths)
        assertTrue(saved.filtering)
        assertTrue(RouteActivity.SKIING in saved.activities)
        assertEquals(setOf("ski"), saved.front)
        assertEquals(paths, FinderFilter().paths(paths))
    }

    @Test
    fun `the handle toggles the list and a drag moves just one step`() {
        val half = FinderLevel.HALF
        assertEquals(half, FinderLevel.SMALL.press())
        assertEquals(FinderLevel.FULL, half.press())
        assertEquals(half, FinderLevel.FULL.press())
        assertEquals(FinderLevel.SMALL, half.drag(down = true))
        assertEquals(half, FinderLevel.SMALL.drag(down = false))
        assertEquals(half, FinderLevel.FULL.drag(down = true))
        assertEquals(FinderLevel.FULL, FinderLevel.FULL.drag(down = false))
    }
}
