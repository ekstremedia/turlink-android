package no.turlink.app.routes

import no.turlink.app.trips.LonLatPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A tile's section, the displayed order along the trail and the search marker have different meanings. */
class RoutePositionsTest {
    private fun trail(
        axis: String? = "ns",
        order: Boolean = true,
    ): RoutePreview {
        val result =
            routeBody("a") {
                put("shape", "sections")
                put("sections", 2)
                put("axis", axis)
            }
        val sections =
            (0..1).joinToString(",", "[", "]") { i ->
                val position = if (order) """"position":${2 - i},""" else ""
                """{"section":$i,$position"shape":"line","length_m":900,"follow":true,"lines":[[[10.1$i,60.1],[10.1$i,60.2]]]}"""
            }
        return RoutesJson.preview(previewBody(result, sections = sections))!!
    }

    @Test
    fun displayOrderDoesNotChangeTheGeometrySection() {
        val preview = trail()
        assertEquals("ns", preview.axis)
        assertEquals(listOf(1, 0), preview.partsInOrder().map { it.section })
        val at = preview.pressedPart(section = 0, at = null)!!
        assertEquals(2, preview.parts[at].displayNumber)
        assertEquals(0, preview.parts[at].section)
        assertEquals(preview.parts[at].lines, RouteLines.lookedAt(preview, at).lines)
    }

    @Test
    fun legacyTilesUseOnlyAnUnambiguousLocalMatch() {
        val legacy = trail(axis = null, order = false)
        assertEquals(emptyList<RoutePart>(), legacy.partsInOrder())
        assertEquals(1, legacy.pressedPart(null, LonLatPoint(10.11, 60.145)))
        assertNull(legacy.pressedPart(null, LonLatPoint(10.105, 60.145)))
        assertNull(legacy.pressedPart(null, LonLatPoint(10.18, 60.145)))
        assertNull(legacy.pressedPart(3, LonLatPoint(10.11, 60.145)))
        assertNull(legacy.pressedPart(null, null))
        val same = legacy.copy(parts = legacy.parts.map { it.copy(lines = legacy.parts[0].lines) })
        assertNull(same.pressedPart(null, LonLatPoint(10.1, 60.1)))
    }

    @Test
    fun noDirectionOrIncompleteOrderMeansNoStrip() {
        assertEquals(emptyList<RoutePart>(), trail(axis = "unknown").partsInOrder())
        val preview = trail()
        assertEquals(emptyList<RoutePart>(), preview.copy(parts = preview.parts.take(1)).partsInOrder())
        assertEquals(emptyList<RoutePart>(), preview.copy(parts = preview.parts.map { it.copy(position = 1) }).partsInOrder())
    }
}
