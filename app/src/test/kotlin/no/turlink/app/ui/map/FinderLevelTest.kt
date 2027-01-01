package no.turlink.app.ui.map

import org.junit.Assert.assertEquals
import org.junit.Test

/** Only dragging down or moving the map can collapse a half-open finder. */
class FinderLevelTest {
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
