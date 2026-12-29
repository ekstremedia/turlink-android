package no.turlink.app.routes

import no.turlink.app.trips.LonLatPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Which line a preview's warnings are worked out along (map-screen R52): the whole one, else the coarse one, of the part chosen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PreviewedLineTest {
    private val parts =
        """[{"section":0,"shape":"line","length_m":900,"follow":true,"lines":[[[10.1,60.1],[10.1,60.2]]]},
        {"section":1,"shape":"line","length_m":900,"follow":true,"lines":[[[12.1,60.1],[12.1,60.2]]]}]"""

    private val preview =
        RoutesJson.preview(previewBody(routeBody("a") { put("shape", "sections").put("sections", 2) }, sections = parts))!!

    private val open = OpenRoute(RoutePick.Unlisted("a", "Rute a"), preview)

    private fun made(lon: Double) = listOf(LonLatPoint(lon, 60.1), LonLatPoint(lon, 60.15), LonLatPoint(lon, 60.2))

    /** Two lines of the first part, one of the second and one outside the told parts. */
    private val whole = RouteWhole(listOf(made(10.0), made(10.5), made(12.0), made(8.0)), listOf(2, 1))

    private fun of(
        part: Int? = null,
        whole: Boolean = false,
        lost: Boolean = false,
    ) = PreviewedLine.Of("a", part, "7", whole, lost)

    @Test
    fun `there is none before the preview`() = assertNull(OpenRoute(RoutePick.Unlisted("a")).previewed)

    @Test
    fun `the preview's coarse line until the whole one is here, of the part that is chosen`() {
        assertEquals(of(), open.previewed!!.of)
        assertEquals(preview.lines, open.previewed!!.lines)
        val second = open.copy(part = 1).previewed!!
        assertEquals(of(part = 1), second.of)
        assertEquals(preview.parts[1].lines, second.lines)
    }

    @Test
    fun `the whole line, all of it or the part's own`() {
        val here = open.copy(whole = whole)
        assertEquals(of(whole = true), here.previewed!!.of)
        assertEquals(whole.lines, here.previewed!!.lines)
        assertEquals(whole.lines.subList(0, 2), here.copy(part = 0).previewed!!.lines)
        val second = here.copy(part = 1).previewed!!
        assertEquals(of(part = 1, whole = true), second.of)
        assertEquals(listOf(made(12.0)), second.lines)
    }

    @Test
    fun `a whole line that does not say which is the part's gives no line of the part's`() {
        for (full in listOf(RouteWhole(whole.lines, null), RouteWhole(whole.lines, listOf(4, 0)), RouteWhole(whole.lines, listOf(4)))) {
            val line = open.copy(whole = full, part = 1).previewed!!
            assertEquals("${full.partLines}", of(part = 1, lost = true), line.of)
            assertEquals(preview.parts[1].lines, line.lines)
        }
        // And one of no points is no whole line at all, along which nothing would be found.
        assertEquals(of(lost = true), open.copy(whole = RouteWhole(emptyList(), null)).previewed!!.of)
    }
}
