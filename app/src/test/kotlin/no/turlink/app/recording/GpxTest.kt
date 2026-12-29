package no.turlink.app.recording

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The GPX the person takes away (R37 "Download GPX", R24 "export before delete", decision 17): the device's **originals**, hidden
 * fixes included, one `<trkseg>` for each segment. It is the person's own file; the upload never sees these (R19).
 */
class GpxTest {
    private fun original(
        n: Int,
        lat: Double,
        lon: Double,
        ele: Double? = null,
        gap: Boolean = false,
        hidden: Boolean = false,
        t: Long = 1_700_000_000_000L + n * 5_000L,
    ) = Original(n, Fix(t = t, lat = lat, lon = lon, ele = ele), hidden = hidden, gap = gap)

    @Test
    fun `a walk with a break is two segments, and the hidden fixes are in the file`() {
        val gpx =
            Gpx.write(
                listOf(
                    GpxTrack(
                        name = "Askjem",
                        originals =
                            listOf(
                                original(0, 61.0, 8.0, ele = 100.0),
                                original(1, 61.001, 8.0, hidden = true),
                                original(2, 61.002, 8.0, gap = true),
                                original(3, 61.003, 8.0),
                            ),
                    ),
                ),
            )
        assertEquals(2, Regex("<trkseg>").findAll(gpx).count())
        assertEquals(4, Regex("<trkpt ").findAll(gpx).count())
        assertTrue(gpx.contains("""<trkpt lat="61.001" lon="8">""") || gpx.contains("""<trkpt lat="61.001" lon="8.0">"""))
        // The break is between the second and the third point.
        val firstSegment = gpx.substringAfter("<trkseg>").substringBefore("</trkseg>")
        assertEquals(2, Regex("<trkpt ").findAll(firstSegment).count())
    }

    @Test
    fun `a point carries its height and its time to the millisecond, in UTC`() {
        val gpx = Gpx.write(listOf(GpxTrack("x", listOf(original(0, 61.5, 8.25, ele = 1450.5, t = 1_700_000_000_123L)))))
        assertTrue(gpx, gpx.contains("""<trkpt lat="61.5" lon="8.25"><ele>1450.5</ele><time>2023-11-14T22:13:20.123Z</time></trkpt>"""))
    }

    @Test
    fun `numbers are plain decimals, never an exponent`() {
        val gpx = Gpx.write(listOf(GpxTrack("x", listOf(original(0, 0.0000001, -0.0000002, ele = 0.00001)))))
        assertFalse(gpx, gpx.contains("E-"))
        assertTrue(gpx, gpx.contains("""lat="0.0000001""""))
    }

    @Test
    fun `a name is escaped, and an empty one is left out`() {
        val named = Gpx.write(listOf(GpxTrack("Tom & <Jerry>", listOf(original(0, 61.0, 8.0)))))
        assertTrue(named, named.contains("<name>Tom &amp; &lt;Jerry&gt;</name>"))
        val unnamed = Gpx.write(listOf(GpxTrack("  ", listOf(original(0, 61.0, 8.0)))))
        assertFalse(unnamed, unnamed.contains("<name>"))
    }

    @Test
    fun `several trips are several tracks of one file, in the order given`() {
        val gpx =
            Gpx.write(
                listOf(
                    GpxTrack("A", listOf(original(0, 61.0, 8.0))),
                    GpxTrack("B", listOf(original(0, 62.0, 9.0))),
                ),
            )
        assertEquals(2, Regex("<trk>").findAll(gpx).count())
        assertTrue(gpx.indexOf("<name>A</name>") < gpx.indexOf("<name>B</name>"))
        assertTrue(gpx.startsWith("""<?xml version="1.0" encoding="UTF-8"?>"""))
        assertTrue(gpx.contains("""creator="TurLink https://turlink.no""""))
    }

    @Test
    fun `a track with no fix with a position makes no track`() {
        val gpx = Gpx.write(listOf(GpxTrack("empty", emptyList())))
        assertFalse(gpx.contains("<trk>"))
    }

    @Test
    fun `no sensor and no account detail is written, only the position, the height and the time`() {
        val rich =
            Original(
                0,
                Fix(
                    t = 1L,
                    lat = 61.0,
                    lon = 8.0,
                    ele = 5.0,
                    hAcc = 3.0,
                    pressure = 990.0,
                    steps = 12,
                    battery = 80,
                    netTransport = "wifi",
                ),
                hidden = false,
            )
        val gpx = Gpx.write(listOf(GpxTrack("x", listOf(rich))))
        listOf("pressure", "battery", "steps", "wifi", "<extensions>").forEach { assertFalse(it, gpx.contains(it)) }
    }

    @Test
    fun `the file is named after the typed name, or after the day (the web's rule)`() {
        assertEquals("turlink-Askjem-rundt.gpx", Gpx.fileName("Askjem rundt", "2026-12-18"))
        assertEquals("turlink-2026-12-18.gpx", Gpx.fileName("", "2026-12-18"))
        assertEquals("turlink-2026-12-18.gpx", Gpx.fileName(null, "2026-12-18"))
        // Characters a file system refuses become a space, and runs of spaces one dash.
        assertEquals("turlink-a-b-c.gpx", Gpx.fileName("a/b:c", "2026-12-18"))
        assertEquals("turlink-2026-12-18.gpx", Gpx.fileName("///", "2026-12-18"))
    }

    @Test
    fun `the day is the walk's own day at its own offset from UTC`() {
        // 23:30 UTC on the 17th is 00:30 on the 18th in Norway in winter (+1 h).
        val lateEvening = 1_766_014_200_000L
        assertEquals("2025-12-18", Gpx.isoDay(lateEvening, utcOffsetS = 3600))
        assertEquals("2025-12-17", Gpx.isoDay(lateEvening, utcOffsetS = 0))
    }
}
