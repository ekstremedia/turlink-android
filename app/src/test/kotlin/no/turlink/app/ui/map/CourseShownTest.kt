package no.turlink.app.ui.map

import no.turlink.app.trips.LonLatPoint
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The words of a mark stand where the line is not. */
class CourseShownTest {
    private val south = LonLatPoint(10.0, 60.0)
    private val north = LonLatPoint(10.0, 60.01)
    private val east = LonLatPoint(10.02, 60.0)

    @Test
    fun `words are under a line that goes up from them and over one that goes down`() {
        val up = listOf(south, north)
        assertFalse(CourseShown.wordsAbove(south, up))
        assertTrue(CourseShown.wordsAbove(north, up))
        assertFalse("whichever way it is gone", CourseShown.wordsAbove(south, up.reversed()))
        assertTrue("level", CourseShown.wordsAbove(south, listOf(south, east)))
        assertTrue("no line at all", CourseShown.wordsAbove(south, emptyList()))
    }

    @Test
    fun `where a loop begins both of its ends count`() {
        assertFalse(CourseShown.wordsAbove(south, listOf(south, north, east, south)))
        assertTrue(CourseShown.wordsAbove(north, listOf(north, east, south, north)))
    }
}
