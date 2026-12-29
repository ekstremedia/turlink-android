package no.turlink.app.ui.map

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The picture on a route's row (turlink.no's `pictureOf`): a route in tiny pieces far apart would be a few specks, and has its sign instead. */
class RoutePictureTest {
    @Test
    fun `a route in tiny pieces far apart has the route's sign and no picture`() {
        assertTrue("three specks", isSpecks(listOf(listOf(0.0, 0.0, 4.0, 3.0), listOf(120.0, 90.0, 126.0, 98.0), listOf(240.0, 10.0))))
        assertTrue("nothing at all", isSpecks(emptyList()))
    }

    @Test
    fun `a route in pieces that are long enough together has its picture`() {
        assertFalse(isSpecks(listOf(listOf(0.0, 0.0, 30.0, 0.0), listOf(200.0, 200.0, 200.0, 230.0))))
        assertFalse("one line", isSpecks(listOf(listOf(0.0, 0.0, 120.0, 40.0, 240.0, 90.0))))
    }
}
