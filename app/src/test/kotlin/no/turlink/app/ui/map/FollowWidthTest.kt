package no.turlink.app.ui.map

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The followed route is as wide by the zoom as turlink.no draws it: lines from afar, and a road to walk on close by (R27). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FollowWidthTest {
    @Test
    fun `a width that goes by the zoom is thin from zoom 9 and out and full from 13`() {
        assertEquals("[interpolate, [linear], [zoom], 9.0, 3.5, 13.0, 10.5]", followWidth().toArray().contentDeepToString())
        assertEquals("[interpolate, [linear], [zoom], 9.0, 5.5, 13.0, 14.0]", followCasing().toArray().contentDeepToString())
    }
}
