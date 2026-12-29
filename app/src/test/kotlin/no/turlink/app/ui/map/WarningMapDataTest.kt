package no.turlink.app.ui.map

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import no.turlink.app.recording.DeviceSettings
import no.turlink.app.ui.warnings.Item
import no.turlink.app.warnings.AFTER
import no.turlink.app.warnings.AreaWarning
import no.turlink.app.warnings.ForecastDay
import no.turlink.app.warnings.NOW
import no.turlink.app.warnings.ShownAreas
import no.turlink.app.warnings.ShownAvalanche
import no.turlink.app.warnings.ShownWarnings
import no.turlink.app.warnings.Source
import no.turlink.app.warnings.SourceState
import no.turlink.app.warnings.TODAY
import no.turlink.app.warnings.TOMORROW
import no.turlink.app.warnings.WarningRead
import no.turlink.app.warnings.WarningsSite
import no.turlink.app.warnings.at
import no.turlink.app.warnings.days
import no.turlink.app.warnings.flood
import no.turlink.app.warnings.outlinesJson
import no.turlink.app.warnings.shownAll
import no.turlink.app.warnings.shownAreas
import no.turlink.app.warnings.shownAvalanche
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

private val ALL = setOf(Source.AVALANCHE, Source.FLOOD, Source.LANDSLIDE)
private const val MIDNIGHT_BEFORE = "2026-12-24T22:59:30.000Z"
private const val MIDNIGHT_AFTER = "2026-12-24T23:00:30.000Z"

/** Squares over region 3003 (10 to 11 degrees east, 60 to 61 north), and one of its own north of it. */
private val OVER = 10.0 to 60.0
private val APART = 10.0 to 62.0

private fun outlines(vararg at: Pair<Any, Pair<Double, Double>>) = WarningRead.outlines(outlinesJson(*at))!!

private fun hazard(
    warnings: List<AreaWarning>,
    vararg at: Pair<Any, Pair<Double, Double>>,
) = shownAreas(warnings, outlines(*at))

private fun ShownWarnings.asOf(
    time: Long,
    site: WarningsSite = WarningsSite.ON,
) = ShownWarnings(site, avalanche, flood, landslide, weather, time)

/** What the map has of the warnings, as data: the web's `tests/unit/warnings-layer.test.ts` and the notes of its component. */
class WarningMapDataTest {
    private fun levels(drawn: Map<Source, List<DrawnArea>>) = drawn.mapValues { (_, areas) -> areas.map { it.id to it.level } }

    @Test
    fun `every region is drawn, and one the day says nothing of is unknown`() {
        val shown = shownAll()

        assertEquals(mapOf(Source.AVALANCHE to listOf("3003" to 3, "3028" to 2)), levels(drawnAreas(shown, ALL - FLOODS, 0)))
        assertEquals(listOf("3003" to 2, "3028" to -1), levels(drawnAreas(shown, ALL, 1))[Source.AVALANCHE])
        // No forecast for the day after: every region is there, unknown.
        assertEquals(listOf("3003" to -1, "3028" to -1), levels(drawnAreas(shown, ALL, 2))[Source.AVALANCHE])
    }

    @Test
    fun `a layer that is off, a site with the warnings off and shapes that are not here draw nothing`() {
        val shown = shownAll()
        assertTrue(drawnAreas(shown, emptySet(), 0).isEmpty())
        assertTrue(drawnAreas(shown.asOf(NOW, WarningsSite.OFF), ALL, 0).isEmpty())
        val bare = shownAll(avalanche = shownAvalanche().copy(regions = null, areas = false))
        assertNull(drawnAreas(bare, ALL, 0)[Source.AVALANCHE])
    }

    @Test
    fun `a hazard draws the warnings of the day, and one past its end is gone`() {
        val shown = shownAll(flood = hazard(listOf(flood(1, level = 4), flood(2)), 1 to OVER, 2 to APART))

        assertEquals(listOf("1" to 4, "2" to 2), levels(drawnAreas(shown, setOf(Source.FLOOD), 0))[Source.FLOOD])
        // 07:00 to 06:59 is the next day's too, for its morning; not the day after's.
        assertEquals(2, drawnAreas(shown, setOf(Source.FLOOD), 1).getValue(Source.FLOOD).size)
        assertTrue(drawnAreas(shown, setOf(Source.FLOOD), 2).getValue(Source.FLOOD).isEmpty())
        val ended = shown.asOf(at("2026-12-25T06:00:00.000Z"))
        assertTrue(drawnAreas(ended, setOf(Source.FLOOD), 0).getValue(Source.FLOOD).isEmpty())
    }

    @Test
    fun `midnight in Norway moves the days`() {
        val shown = shownAll()
        val before = drawnAreas(shown.asOf(at(MIDNIGHT_BEFORE)), setOf(Source.AVALANCHE), 0)
        val after = drawnAreas(shown.asOf(at(MIDNIGHT_AFTER)), setOf(Source.AVALANCHE), 0)

        assertEquals(listOf("3003" to 3, "3028" to 2), levels(before)[Source.AVALANCHE])
        // Today is the 25th: what was tomorrow's.
        assertEquals(listOf("3003" to 2, "3028" to -1), levels(after)[Source.AVALANCHE])
    }

    @Test
    fun `a sign says the level, a dash, a question mark or the kind and the level`() {
        assertEquals(listOf("?", "–", "1", "5"), listOf(-1, 0, 1, 5).map { signText(Source.AVALANCHE, it, "") })
        assertEquals("Flom 3", signText(Source.FLOOD, 3, "Flom"))
        assertEquals("Jordskred 4", signText(Source.LANDSLIDE, 4, "Jordskred"))
    }

    @Test
    fun `grey for not assessed and unknown, the level's own colour for the rest`() {
        assertEquals(levelColour(0), levelColour(-1))
        assertEquals("#c3cbc7", levelColour(0))
        assertEquals(listOf("#6aaa32", "#f0c000", "#e56a00", "#c8161d", "#4a0a10"), (1..5).map(::levelColour))
    }

    @Test
    fun `the data has a polygon for each area, the higher level last`() {
        val areas = drawnAreas(shownAll(), ALL, 0).getValue(Source.AVALANCHE)

        val features = JSONObject(areaGeoJson(Source.AVALANCHE, areas)).getJSONArray("features")

        assertEquals(2, features.length())
        val first = features.getJSONObject(0)
        assertEquals(2, first.getJSONObject("properties").getInt("level"))
        assertEquals(signImage(Source.AVALANCHE, 2), first.getJSONObject("properties").getString("sign"))
        assertEquals("#f0c000", first.getJSONObject("properties").getString("colour"))
        assertEquals(3, features.getJSONObject(1).getJSONObject("properties").getInt("level"))
        val geometry = first.getJSONObject("geometry")
        assertEquals("MultiPolygon", geometry.getString("type"))
        val ring = geometry.getJSONArray("coordinates").getJSONArray(0).getJSONArray(0)
        assertEquals(5, ring.length())
        assertEquals(12.0, ring.getJSONArray(0).getDouble(0), 0.0)
        assertEquals(60.0, ring.getJSONArray(0).getDouble(1), 0.0)
    }

    @Test
    fun `a press answers with everything warned under it, the most serious first`() {
        val shown =
            shownAll(
                flood = hazard(listOf(flood(1, level = 4)), 1 to OVER),
                landslide = hazard(listOf(flood(9, level = 2)), 9 to OVER),
            )
        val drawn = drawnAreas(shown, ALL, 0)

        assertEquals(
            listOf(Item(Source.FLOOD, "1"), Item(Source.AVALANCHE, "3003"), Item(Source.LANDSLIDE, "9")),
            warningsAt(drawn, 10.5, 60.5),
        )
        assertEquals(listOf(Item(Source.AVALANCHE, "3028")), warningsAt(drawn, 12.5, 60.5))
        assertTrue(warningsAt(drawn, 11.5, 60.5).isEmpty())
    }

    @Test
    fun `a region with no level is answered only where there is nothing else`() {
        val shown = shownAll(flood = hazard(listOf(flood(1)), 1 to OVER))
        // The day after tomorrow has no forecast, and the flood warning does not reach it either.
        assertEquals(listOf(Item(Source.AVALANCHE, "3003")), warningsAt(drawnAreas(shown, ALL, 2), 10.5, 60.5))
        val unknown = shownAll(avalanche = shownAvalanche().copy(days = emptyList()), flood = shown.flood)
        assertEquals(listOf(Item(Source.FLOOD, "1")), warningsAt(drawnAreas(unknown, ALL, 0), 10.5, 60.5))
    }

    @Test
    fun `nothing is noted when all is well, nor for a layer that is off`() {
        assertEquals(emptyList<WarningNote>(), warningNotes(shownAll(), ALL, 0))
        val broken = shownAll(avalanche = ShownAvalanche(SourceState.UNAVAILABLE), flood = ShownAreas(SourceState.UNAVAILABLE))
        assertEquals(emptyList<WarningNote>(), warningNotes(broken, emptySet(), 0))
        assertEquals(emptyList<WarningNote>(), warningNotes(broken.asOf(NOW, WarningsSite.OFF), ALL, 0))
    }

    @Test
    fun `each thing that is wrong with a layer has its line`() {
        fun avalanche(
            of: ShownAvalanche,
            day: Int = 0,
        ) = warningNotes(shownAll(avalanche = of), setOf(Source.AVALANCHE), day).map { it.kind }

        assertEquals(listOf(NoteKind.UNAVAILABLE), avalanche(ShownAvalanche(SourceState.UNAVAILABLE)))
        assertEquals(listOf(NoteKind.NO_AREAS), avalanche(shownAvalanche().copy(regions = null, areas = false)))
        assertEquals(listOf(NoteKind.NO_DAY), avalanche(shownAvalanche(), day = 2))
        assertEquals(listOf(NoteKind.OLD), avalanche(shownAvalanche().copy(state = SourceState.OLD)))
        assertEquals(
            listOf(NoteKind.NO_AREAS, NoteKind.OLD),
            avalanche(shownAvalanche().copy(state = SourceState.OLD, regions = null, areas = false)),
        )
        // While it is fetched nothing is said to be missing.
        assertEquals(emptyList<NoteKind>(), avalanche(ShownAvalanche(SourceState.UNAVAILABLE, pending = true)))
        assertEquals(
            listOf(NoteKind.OLD),
            avalanche(shownAvalanche().copy(state = SourceState.OLD, areas = false, pending = true)),
        )
    }

    @Test
    fun `a warning with no area, an old list and a day past the list are noted for a hazard`() {
        fun floods(
            of: ShownAreas<AreaWarning>,
            day: Int = 0,
        ) = warningNotes(shownAll(flood = of), setOf(Source.FLOOD), day).map { it.kind }

        assertEquals(listOf(NoteKind.UNAVAILABLE), floods(ShownAreas(SourceState.UNAVAILABLE)))
        assertEquals(listOf(NoteKind.NOT_ON_MAP), floods(shownAreas(listOf(flood(1), flood(2)), outlines(1 to OVER))))
        assertEquals(emptyList<NoteKind>(), floods(hazard(listOf(flood(1)), 1 to OVER)))
        // A current list with nothing for the day is an answer, not a fault.
        assertEquals(emptyList<NoteKind>(), floods(shownAreas()))
        assertEquals(
            listOf(NoteKind.OLD, NoteKind.UNTOLD),
            floods(shownAreas<AreaWarning>().copy(state = SourceState.OLD)),
        )
        // Read two days ago, the day after tomorrow is past what was asked.
        assertEquals(listOf(NoteKind.UNTOLD), floods(shownAreas<AreaWarning>().copy(fetched = NOW - 3 * 86_400_000L), day = 2))
    }

    @Test
    fun `only the lines that the warnings themselves answer offer the list, and every line but an old one has a link`() {
        val asks = NoteKind.entries.filter { WarningNote(Source.FLOOD, it).asksToRead }
        assertEquals(listOf(NoteKind.NO_AREAS, NoteKind.NOT_ON_MAP), asks)
        assertEquals(listOf(NoteKind.OLD), NoteKind.entries.filterNot { WarningNote(Source.FLOOD, it).link })
    }

    @Test
    fun `no warning for a day is said of the hazards that are on and can tell`() {
        assertEquals(QuietDay(TODAY, listOf(Source.FLOOD, Source.LANDSLIDE)), quietDay(shownAll(), ALL, 0))
        assertEquals(QuietDay(TOMORROW, listOf(Source.FLOOD)), quietDay(shownAll(), setOf(Source.FLOOD), 1))
        assertEquals(AFTER, quietDay(shownAll(), ALL, 2)?.date)
        // Avalanche has a level for every region: there is no such thing as none.
        assertNull(quietDay(shownAll(), setOf(Source.AVALANCHE), 0))
        assertNull(quietDay(shownAll(flood = hazard(listOf(flood(1)), 1 to OVER)), setOf(Source.FLOOD), 0))
        // Never of an old list, one on its way or one that is not there.
        listOf(
            shownAreas<AreaWarning>().copy(state = SourceState.OLD),
            shownAreas<AreaWarning>().copy(pending = true),
            ShownAreas(SourceState.UNAVAILABLE),
        ).forEach { assertNull(quietDay(shownAll(flood = it), setOf(Source.FLOOD), 0)) }
    }

    @Test
    fun `the switches of the settings are the layers, all off to begin with`() {
        assertEquals(emptySet<Source>(), warningLayersOn(DeviceSettings()))
        assertEquals(
            setOf(Source.AVALANCHE, Source.LANDSLIDE),
            warningLayersOn(DeviceSettings(avalanche = true, landslide = true)),
        )
    }

    @Test
    fun `the data is made off the caller's thread, and only for other areas than before`() =
        runBlocking {
            val made = CopyOnWriteArrayList<Pair<Source, String>>()
            val landslide = hazard(listOf(flood(9)), 9 to APART)
            val shown = MutableStateFlow(shownAll(flood = hazard(listOf(flood(1)), 1 to OVER), landslide = landslide))
            val days = MutableStateFlow(0)
            val pictures = CopyOnWriteArrayList<WarningPicture>()
            val job: Job =
                launch {
                    warningPictures(shown, ALL, days, Dispatchers.Default) { source, _ ->
                        made.add(source to Thread.currentThread().name)
                        "${source.wire} ${made.size}"
                    }.collect { pictures.add(it) }
                }

            suspend fun until(count: Int) = withTimeout(5_000) { while (pictures.size < count) yield() }

            until(1)
            assertEquals(ALL.toList(), made.map { it.first })
            assertTrue(made.none { it.second == Thread.currentThread().name })

            // A tick of the clock: another showing of the same, and nothing is made of it.
            val first = shown.value
            shown.value = first.asOf(NOW + 60_000)
            Thread.sleep(SETTLE_MS)
            yield()
            assertEquals(1, pictures.size)
            assertEquals(3, made.size)

            // Another day: the regions' levels are others, the flood area is the same and keeps its data.
            days.value = 1
            until(2)
            assertEquals(listOf(Source.AVALANCHE), made.drop(3).map { it.first })
            assertSame(pictures[0].data.getValue(Source.FLOOD), pictures[1].data.getValue(Source.FLOOD))
            assertNotEquals(pictures[0].data[Source.AVALANCHE], pictures[1].data[Source.AVALANCHE])

            // A newer list that says other levels, of the same shapes.
            val regions = first.avalanche.regions
            val newer = listOf(ForecastDay(TOMORROW, days()[1].to, mapOf(3003 to 5)))
            shown.value =
                shownAll(avalanche = shownAvalanche().copy(days = newer, regions = regions), flood = first.flood, landslide = landslide)
            until(3)
            assertEquals(listOf(Source.AVALANCHE, Source.AVALANCHE), made.drop(3).map { it.first })
            job.cancel()
        }

    @Test
    fun `the areas go under the contours, the roads or the paths, the kinds in their order`() {
        fun has(vararg ids: String): (String) -> Boolean = { it in ids }
        val outdoor = has("contour-minor", "road-service-casing", "steps", "water-name", "tl-zones-fill")

        assertEquals("contour-minor", areasUnder(Source.AVALANCHE, outdoor))
        assertEquals("road-service-casing", areasUnder(Source.FLOOD, has("road-service-casing", "steps", "tl-zones-fill")))
        assertEquals("steps", areasUnder(Source.LANDSLIDE, has("steps", "water-name", "tl-zones-fill")))
        assertEquals("tl-zones-fill", areasUnder(Source.LANDSLIDE, has("tl-zones-fill")))
        assertEquals("water-name", signsUnder(Source.AVALANCHE, outdoor))
        assertEquals("tl-zones-fill", signsUnder(Source.AVALANCHE, has("tl-zones-fill")))
        // One that comes after a later kind goes under it.
        val later = has("contour-minor", "water-name", warningFillId(Source.LANDSLIDE), warningSignId(Source.LANDSLIDE))
        assertEquals(warningFillId(Source.LANDSLIDE), areasUnder(Source.AVALANCHE, later))
        assertEquals(warningSignId(Source.LANDSLIDE), signsUnder(Source.FLOOD, later))
        assertEquals("water-name", signsUnder(Source.LANDSLIDE, later))
    }

    private companion object {
        /** Long enough for a showing to have been looked at. */
        const val SETTLE_MS = 200L
        val FLOODS = setOf(Source.FLOOD, Source.LANDSLIDE)
    }
}
