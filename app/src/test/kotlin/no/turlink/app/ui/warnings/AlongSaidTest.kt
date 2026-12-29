package no.turlink.app.ui.warnings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import no.turlink.app.routes.PreviewedLine
import no.turlink.app.warnings.AFTER
import no.turlink.app.warnings.AreaWarning
import no.turlink.app.warnings.ForecastDay
import no.turlink.app.warnings.NOW
import no.turlink.app.warnings.ShownWarnings
import no.turlink.app.warnings.Source
import no.turlink.app.warnings.SourceState
import no.turlink.app.warnings.WarnedLine
import no.turlink.app.warnings.WarningLanguage
import no.turlink.app.warnings.WarningWords
import no.turlink.app.warnings.WeatherWarning
import no.turlink.app.warnings.at
import no.turlink.app.warnings.days
import no.turlink.app.warnings.flood
import no.turlink.app.warnings.met
import no.turlink.app.warnings.shownAll
import no.turlink.app.warnings.shownAreas
import no.turlink.app.warnings.shownAvalanche
import no.turlink.app.warnings.square
import no.turlink.app.warnings.warnedAlong
import no.turlink.app.warnings.warnedLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val NONE = "Det er ikke noe varsel om snøskred, flom eller jordskred langs ruta i dag, i morgen eller i overmorgen."
private const val NONE_WEATHER =
    "Det er ikke noe varsel om snøskred, flom, jordskred eller vær på land langs ruta i dag, i morgen eller i overmorgen. " +
        "Varsler til sjøs er ikke tatt med."
private const val COMING_LINE = "Henter hele rutelinja. Flere varsler kan komme til …"
private const val LOST_LINE = "Hele rutelinja kunne ikke hentes, så vi vet ikke hvilke varsler ruta krysser."

/**
 * What is said along a previewed route (map-screen R52, "Along a route"). The made-up regions are squares at 10 to 11 and 12
 * to 13 degrees east, 60 to 61 north, and the lines are made up too.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "nb")
class AlongSaidTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val words = WarningWords("nb") { id, args -> context.getString(id, *args) }

    private val west = warnedLine(10.2 to 60.2, 10.4 to 60.4)
    private val nowhere = warnedLine(8.0 to 61.6, 8.1 to 61.62)

    /** The two days of the made-up list and a third, so that all three can be told. */
    private fun threeDays(third: Map<Int, Int> = mapOf(3003 to 0, 3028 to 0)) =
        days() + ForecastDay(AFTER, at("2026-12-26T22:59:59.000Z"), third)

    private fun quiet() = shownAll(avalanche = shownAvalanche().copy(days = threeDays()))

    private fun said(
        shown: ShownWarnings,
        line: WarnedLine = west,
        whole: Boolean = true,
        lost: Boolean = false,
    ): AlongSaid {
        val told = runBlocking { warnedAlong(shown, listOf(line), NOW, Dispatchers.Unconfined) }
        return words.along(AlongRoute(PreviewedLine.Of("a", null, "1", whole, lost), shown, told, NOW))
    }

    /** What is said beside the rows. "None" in full never stands with a note. */
    private fun AlongSaid.texts(): List<String> {
        assertTrue("none beside $notes and $rows", none == null || (notes.isEmpty() && rows.isEmpty()))
        return listOfNotNull(none) + notes.map { it.text }
    }

    @Test
    fun `R52 a row has its words, its area and its three days, the highest level first`() {
        val levels = days().map { if (it.date.dayOfMonth == 25) it.copy(levels = it.levels + (3003 to 4)) else it }
        val here =
            said(
                shownAll(
                    avalanche = shownAvalanche().copy(days = levels),
                    flood = shownAreas(listOf(flood(7)), mapOf("7" to square(10.0, 60.0))),
                    // No shape of its own: of every route.
                    landslide = shownAreas(listOf(flood(9, level = 3, area = "Vestlandet")), emptyMap()),
                    weather = shownAreas(listOf(met("a")), emptyMap()),
                ),
            )
        assertEquals(listOf(Source.AVALANCHE, Source.LANDSLIDE, Source.FLOOD, Source.WEATHER), here.rows.map { it.item.source })
        val (avalanche, landslide, flooded, weather) = here.rows
        assertEquals("Snøskredfare 4: Stor", avalanche.title)
        assertEquals("Nordenskiöld Land", avalanche.place)
        assertEquals("I dag: 3 · I morgen: 4 · lør. 26.: Ukjent", avalanche.days)
        assertEquals("the sheet opens on the first day with the row's level", 1, avalanche.day)

        assertEquals("Jordskredfare 3: Oransje nivå", landslide.title)
        assertEquals("Vestlandet", landslide.place)
        assertEquals(WarningLanguage.NB, landslide.language)
        assertEquals("I dag · I morgen til kl. 06:59 · ikke avgrenset på kartet", landslide.days)
        assertEquals(0, landslide.day)
        assertEquals("I dag · I morgen til kl. 06:59", flooded.days)

        assertEquals("Skogbrannfare 2: Gult nivå", weather.title)
        assertEquals("Deler av Østlandet", weather.place)
        assertTrue(weather.days, weather.days.startsWith("I dag · til ") && weather.days.endsWith(" · ukjent hvor det gjelder"))

        assertEquals(listOf("Varsel: Varsom.no", "Værvarsler: MET Norway"), here.credits.map { it.name })
        assertEquals(listOf("https://www.varsom.no/", "https://www.met.no/"), here.credits.map { it.address })
    }

    @Test
    fun `R52 not assessed is said of a day, and a region at 0 all three has no row`() {
        val one = threeDays(third = mapOf(3003 to 0, 3028 to 0))
        assertEquals(
            "I dag: 3 · I morgen: 2 · lør. 26.: Ikke vurdert",
            said(shownAll(shownAvalanche().copy(days = one))).rows.single().days,
        )
        val calm = one.map { it.copy(levels = mapOf(3003 to 0, 3028 to 0)) }
        val here = said(shownAll(shownAvalanche().copy(days = calm)))
        assertEquals(emptyList<AlongRow>(), here.rows)
        assertEquals(listOf(NONE), here.texts())
        assertEquals(emptyList<SourceLink>(), here.credits)
    }

    @Test
    fun `R52 none is said of a whole line alone, and a coarse or lost one gives rows and never none`() {
        assertEquals(listOf(NONE), said(quiet(), nowhere).texts())
        assertEquals(listOf(COMING_LINE), said(quiet(), nowhere, whole = false).texts())
        val lost = said(quiet(), nowhere, whole = false, lost = true)
        assertEquals(listOf(LOST_LINE), lost.texts())
        assertEquals(
            "https://www.varsom.no/",
            lost.notes
                .single()
                .link
                ?.address,
        )

        val rows = said(quiet(), west, whole = false)
        assertEquals(1, rows.rows.size)
        assertEquals(listOf(COMING_LINE), rows.texts())
    }

    @Test
    fun `R52 with MET's on none names weather on land, and with them off weather is not spoken of`() {
        val met = shownAll(avalanche = shownAvalanche().copy(days = threeDays()), weather = shownAreas())
        assertEquals(listOf(NONE_WEATHER), said(met, nowhere).texts())
        val off = said(quiet(), nowhere)
        assertEquals(listOf(NONE), off.texts())

        // Nothing fetched at all, and no word of MET: no list has named its warnings.
        val down = said(shownAll(flood = shownAreas<AreaWarning>().copy(state = SourceState.UNAVAILABLE)), nowhere)
        assertTrue("${down.texts()}", down.texts().none { "vær" in it.lowercase() || "MET" in it })
    }

    @Test
    fun `R52 a source that is old, not to be had, untold or on its way is said, and none is not`() {
        val old = quiet().let { shownAll(it.avalanche, flood = it.flood.copy(state = SourceState.OLD)) }
        val saidOld = said(old, nowhere).texts()
        assertTrue("$saidOld", saidOld.any { it.startsWith("Flomvarsel hentet") })
        assertTrue("$saidOld", NONE !in saidOld)

        val undated = shownAll(quiet().avalanche.copy(state = SourceState.OLD, fetched = null))
        val saidUndated = said(undated, nowhere).texts()
        assertTrue("$saidUndated", saidUndated.single().startsWith("Snøskred: Vi vet ikke om ruta krysser et varsel"))

        val down = said(shownAll(quiet().avalanche, flood = shownAreas<AreaWarning>().copy(state = SourceState.UNAVAILABLE)), nowhere)
        assertEquals(listOf("Flomvarslene er ikke tilgjengelige nå."), down.texts())
        assertEquals(
            "Varsom.no",
            down.notes
                .single()
                .link
                ?.name,
        )

        // The made-up list's two days: the third cannot be told of the region the line crosses.
        val untold = said(shownAll())
        assertEquals(listOf("Snøskred: Vi vet ikke om ruta krysser et varsel (lør. 26.)."), untold.texts())
        assertEquals(
            "https://www.varsom.no/snoskred/varsling/",
            untold.notes
                .single()
                .link
                ?.address,
        )

        val metDown = shownAll(quiet().avalanche, weather = shownAreas<WeatherWarning>().copy(state = SourceState.UNAVAILABLE))
        assertEquals(
            "met.no",
            said(metDown, nowhere)
                .notes
                .single()
                .link
                ?.name,
        )

        // Each address once, and named by what it is for.
        val twoDown =
            shownAll(
                quiet().avalanche,
                flood = shownAreas<AreaWarning>().copy(state = SourceState.UNAVAILABLE),
                landslide = shownAreas<AreaWarning>().copy(state = SourceState.UNAVAILABLE),
            )
        assertEquals(listOf("Flom, Jordskred: Varsom.no"), said(twoDown, nowhere).sites.map { it.name })
        assertTrue("one can look elsewhere", !said(twoDown, nowhere).coming)

        val coming = shownAll(quiet().avalanche, flood = shownAreas<AreaWarning>().copy(state = SourceState.UNAVAILABLE, pending = true))
        assertEquals(listOf("Henter varslene …"), said(coming, nowhere).texts())
        assertTrue("there is nothing to open yet", said(coming, nowhere).coming)
        assertTrue(said(quiet(), nowhere, whole = false).coming)
        assertTrue(!said(quiet(), nowhere, whole = false, lost = true).coming)
        assertTrue(!said(quiet(), nowhere).coming)
    }

    @Test
    fun `R52 the first is the highest that puts up a sign, and a lone avalanche level of 1 or 2 is not loud`() {
        // Avalanche 2 stands over a flood warning at 1, which puts a sign up on the map where that does not.
        val both =
            said(
                shownAll(
                    avalanche = shownAvalanche().copy(days = threeDays().map { it.copy(levels = it.levels + (3003 to 2)) }),
                    flood = shownAreas(listOf(flood(7, level = 1)), mapOf("7" to square(10.0, 60.0))),
                ),
            )
        assertEquals(listOf(Source.AVALANCHE to false, Source.FLOOD to true), both.rows.map { it.item.source to it.loud })
        assertEquals(Source.FLOOD, both.first?.item?.source)

        val alone = said(shownAll(avalanche = shownAvalanche().copy(days = threeDays().map { it.copy(levels = it.levels + (3003 to 2)) })))
        assertEquals(Source.AVALANCHE to false, alone.first?.let { it.item.source to it.loud })
        assertEquals(null, said(quiet(), nowhere).first)
    }
}
