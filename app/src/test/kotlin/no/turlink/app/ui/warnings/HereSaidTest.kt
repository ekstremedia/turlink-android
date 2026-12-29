package no.turlink.app.ui.warnings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import no.turlink.app.warnings.AreaWarning
import no.turlink.app.warnings.NOW
import no.turlink.app.warnings.ShownAreas
import no.turlink.app.warnings.ShownAvalanche
import no.turlink.app.warnings.ShownWarnings
import no.turlink.app.warnings.Source
import no.turlink.app.warnings.SourceState
import no.turlink.app.warnings.WarningLanguage
import no.turlink.app.warnings.WarningWords
import no.turlink.app.warnings.WeatherWarning
import no.turlink.app.warnings.days
import no.turlink.app.warnings.flood
import no.turlink.app.warnings.met
import no.turlink.app.warnings.regions
import no.turlink.app.warnings.shownAll
import no.turlink.app.warnings.shownAreas
import no.turlink.app.warnings.shownAvalanche
import no.turlink.app.warnings.square
import no.turlink.app.warnings.warnedAt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What is said of the place looked at (map-screen R52, "The sign on the chip", "In the forecast panel"): which warnings have a
 * sign, which a row, and what is said where a source cannot be told. The made-up regions are at 10 to 11 (level 3) and 12 to
 * 13 (level 2) degrees east, 60 to 61 north.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "nb")
class HereSaidTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val words = WarningWords("nb") { id, args -> context.getString(id, *args) }

    private fun said(
        shown: ShownWarnings,
        lon: Double = 10.5,
        lat: Double = 60.5,
    ) = words.here(WarnedHere(shown, warnedAt(shown, lon, lat)))

    /** The regions with 3003 at [level] today, and 3028 at 2. */
    private fun avalanche(level: Int): ShownAvalanche {
        val today = days().map { it.copy(levels = it.levels + (3003 to level)) }
        return shownAvalanche().copy(days = today)
    }

    private val floodHere = shownAreas(listOf(flood(7)), mapOf("7" to square(10.0, 60.0)))

    @Test
    fun `R52 avalanche 1 and 2 give a row and no sign, 3 gives both, and 0 gives neither`() {
        for (level in listOf(1, 2)) {
            val here = said(shownAll(avalanche = avalanche(level)))
            assertEquals("level $level", listOf(level), here.rows.map { it.level })
            assertNull("level $level has a sign", here.sign)
            assertEquals("Nordenskiöld Land", here.rows.single().place)
        }
        val three = said(shownAll(avalanche = avalanche(3)))
        assertEquals("Snøskredfare 3: Betydelig", three.rows.single().title)
        assertEquals("Snøskredfare 3: Betydelig, Nordenskiöld Land", three.sign?.said)
        assertEquals(1, three.sign?.count)

        val none = said(shownAll(avalanche = avalanche(0)))
        assertTrue("$none", none.rows.isEmpty() && none.sign == null && none.notes.isEmpty())
        // It can be told that there is none, so it is said that this is not safety, and no source is credited for no row.
        assertEquals(emptyList<SourceLink>(), none.credits)
    }

    @Test
    fun `R52 the sign has the highest level and the number, and the rows are the most serious first`() {
        val here =
            said(
                shownAll(
                    avalanche = avalanche(2),
                    flood = floodHere,
                    landslide = shownAreas(listOf(flood(9, level = 4)), mapOf("9" to square(10.0, 60.0))),
                    weather = shownAreas(listOf(met("a", level = 3)), mapOf("a" to square(10.0, 60.0))),
                ),
            )
        assertEquals(listOf(4, 3, 2, 2), here.rows.map { it.level })
        assertEquals(listOf(Source.LANDSLIDE, Source.WEATHER, Source.AVALANCHE, Source.FLOOD), here.rows.map { it.item.source })
        // Avalanche 2 has its row and is not counted.
        assertEquals(3, here.sign?.count)
        assertEquals(4, here.sign?.level)
        assertEquals(listOf("9", "a", "7"), here.sign?.items?.map { it.id })
        assertEquals(listOf("Varsel: Varsom.no", "Værvarsler: MET Norway"), here.credits?.map { it.name })
        assertEquals(listOf("https://www.varsom.no/", "https://www.met.no/"), here.credits?.map { it.address })
    }

    @Test
    fun `R52 a warning without a shape counts wherever one looks, and says so`() {
        val shown =
            shownAll(
                flood = shownAreas(listOf(flood(7))),
                weather = shownAreas(listOf(met("a"))),
            )
        for ((lon, lat) in listOf(10.5 to 60.5, 25.0 to 70.0, -40.0 to 20.0)) {
            val here = said(shown, lon, lat)
            val spread = here.rows.filter { it.item.source != Source.AVALANCHE }
            assertEquals("at $lon $lat", 2, spread.size)
            val flood = spread.first { it.item.source == Source.FLOOD }
            // NVE's own words are marked Norwegian, for a screen reader in another language.
            assertEquals("Deler av Østlandet" to WarningLanguage.NB, flood.area?.let { it.text to it.language })
            assertEquals("ikke avgrenset på kartet", flood.place)
            assertTrue(spread.first { it.item.source == Source.WEATHER }.place.endsWith("ukjent hvor det gjelder"))
            assertTrue("no sign at $lon $lat", (here.sign?.count ?: 0) >= 2)
        }
    }

    @Test
    fun `R52 a level nobody knows is said in words and still gets the sign`() {
        val here = said(shownAll(avalanche = avalanche(0), weather = shownAreas(listOf(met("a", level = 0)))))

        assertEquals("Skogbrannfare: ukjent nivå", here.rows.single().title)
        assertEquals(0, here.sign?.level)
        assertTrue(here.sign!!.said.startsWith("Skogbrannfare: ukjent nivå, Deler av Østlandet, til "))
    }

    @Test
    fun `R52 a source that cannot be told is said, with a link, and hides nothing of the others`() {
        val here =
            said(
                shownAll(
                    avalanche = ShownAvalanche(SourceState.UNAVAILABLE),
                    flood = floodHere,
                    landslide = ShownAreas(SourceState.UNAVAILABLE),
                    weather = ShownAreas(SourceState.UNAVAILABLE),
                ),
            )
        assertEquals(
            listOf(
                "Snøskredvarslene er ikke tilgjengelige nå.",
                "Jordskredvarslene er ikke tilgjengelige nå.",
                "Farevarsler for været er ikke tilgjengelige nå.",
            ),
            here.notes.map { it.text },
        )
        assertEquals(listOf("Varsom.no", "Varsom.no", "met.no"), here.notes.map { it.link?.name })
        assertEquals(listOf(Source.FLOOD), here.rows.map { it.item.source })
        assertEquals("the flood alone is told", 1, here.sign?.count)
    }

    @Test
    fun `R52 with no source to tell nothing is said of safety`() {
        val here =
            said(
                shownAll(
                    avalanche = ShownAvalanche(SourceState.UNAVAILABLE),
                    flood = ShownAreas(SourceState.UNAVAILABLE),
                    landslide = ShownAreas(SourceState.UNAVAILABLE),
                ),
            )
        assertEquals(3, here.notes.size)
        assertNull(here.credits)
        assertNull(here.sign)
    }

    @Test
    fun `R52 a region with no level today, or no areas, cannot be told`() {
        val withoutLevel = shownAvalanche().copy(days = days().map { it.copy(levels = emptyMap()) })
        val withoutDay = shownAvalanche().copy(days = emptyList())
        val withoutAreas = shownAvalanche().copy(regions = null)
        for (avalanche in listOf(withoutLevel, withoutDay, withoutAreas)) {
            val here = said(shownAll(avalanche = avalanche))
            assertEquals(listOf("Snøskredvarslene er ikke tilgjengelige nå."), here.notes.map { it.text })
        }
    }

    @Test
    fun `R52 MET's warnings that the list does not name are not spoken of, neither as none nor as missing`() {
        val here =
            said(
                shownAll(
                    avalanche = ShownAvalanche(SourceState.UNAVAILABLE),
                    flood = ShownAreas(SourceState.UNAVAILABLE),
                    landslide = ShownAreas(SourceState.UNAVAILABLE),
                    weather = null,
                ),
            )
        val all = here.notes.joinToString { "${it.text} ${it.link}" }
        assertTrue(all, "vær" !in all.lowercase() && "met.no" !in all)
    }

    @Test
    fun `R52 while the answers are on their way it says so, and calls nothing missing`() {
        val here =
            said(
                shownAll(
                    avalanche = ShownAvalanche(SourceState.UNAVAILABLE, pending = true),
                    flood = ShownAreas(SourceState.UNAVAILABLE, pending = true),
                    landslide = ShownAreas(SourceState.UNAVAILABLE, pending = true),
                ),
            )
        assertEquals(listOf("Henter varslene …"), here.notes.map { it.text })
        assertNull(here.credits)
    }

    @Test
    fun `R52 an old source says from when it is, in the panel and in the sign's name`() {
        val old: ShownAreas<AreaWarning> = floodHere.copy(state = SourceState.OLD)
        val here = said(shownAll(avalanche = avalanche(0), flood = old))

        val since = "Flomvarsel hentet ${words.times.stamp(NOW)}. Nyere kunne ikke hentes."
        assertEquals(listOf(since), here.notes.map { it.text })
        assertNull(here.notes.single().link)
        assertEquals("Flomfare 2: Gult nivå, Deler av Østlandet. $since", here.sign?.said)

        // One that is old and does not say from when: it is not to be leaned on, and is never silent.
        val undated = said(shownAll(avalanche = avalanche(1).copy(state = SourceState.OLD, fetched = null), flood = floodHere))
        assertEquals(listOf("Snøskredvarslene er ikke tilgjengelige nå."), undated.notes.map { it.text })

        // Two that are old, for a screen reader: one stop between them, not two.
        val both = said(shownAll(avalanche = avalanche(3).copy(state = SourceState.OLD), flood = old)).sign?.said.orEmpty()
        assertTrue(both, "hentes. " in both && ".." !in both)
    }

    @Test
    fun `R52 a warning from an earlier day says until when it holds`() {
        val tomorrow = NOW + 17 * 3_600_000L
        val shown = floodHere.let { shownAll(avalanche = avalanche(0), flood = it) }
        val later = ShownWarnings(shown.site, shown.avalanche, shown.flood, shown.landslide, shown.weather, tomorrow)
        val row = said(later).rows.single()
        assertEquals("Deler av Østlandet", row.area?.text)
        assertEquals("til kl. 06:59", row.place)
    }

    @Test
    fun `R52 MET's area is in MET's own language, marked`() {
        val warning: WeatherWarning = met("a")
        val here = said(shownAll(avalanche = avalanche(0), weather = shownAreas(listOf(warning))))
        assertEquals(
            "Deler av Østlandet",
            here.rows
                .single()
                .area
                ?.text,
        )
        assertEquals(
            "nb",
            here.rows
                .single()
                .area
                ?.language
                ?.wire,
        )
    }

    @Test
    fun `the regions of the made-up shapes are where the tests look`() {
        assertEquals(listOf(3003, 3028), regions().map { it.number })
    }
}
