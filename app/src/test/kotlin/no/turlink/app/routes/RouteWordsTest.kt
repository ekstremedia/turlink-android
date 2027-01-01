package no.turlink.app.routes

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import no.turlink.app.favourites.Favourite
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.trips.Box
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.ui.map.favouriteRows
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

/** What the finder says of a route, in words a walker can trust (`docs/map-screen.md`, "What is told of a route is true for the walker"). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RouteWordsTest {
    private fun words(tag: String = "nb"): RouteWords {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val context =
            app.createConfigurationContext(
                Configuration(app.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) },
            )
        return RouteWords(NumbersFormat.style(tag)) { id, args -> context.getString(id, *args) }
    }

    @Test
    fun favouritesUseNamesAcrossSourcesAndKeepNewestFirst() {
        val numbered = line.copy(label = RouteLabel.NUMBERED, name = "Lange_stien", number = "12a")
        val shared = line.copy(id = "b", name = "Til sjøen", communityRevision = "1")
        val saved = listOf(Favourite("a", 1L, numbered), Favourite("b", 2L, shared))
        val kept = favouriteRows(saved, words(), null, "Borte")
        assertEquals(listOf("Til sjøen", "Lange stien"), kept.map { it.title })
        assertEquals(listOf(true, false), kept.map { it.favourite.byWalker })
    }

    private val line =
        RouteSummary(
            id = "a",
            outing = false,
            label = RouteLabel.NAMED,
            name = "Vannstien",
            activity = RouteActivity.WALKING,
            gradeState = "ungraded",
            shape = RouteShape.LINE,
            sections = 1,
            lengthM = 4210.0,
            bounds = Box(10.0, 60.0, 10.1, 60.1),
            follow = true,
        )

    private fun row(
        summary: RouteSummary,
        awayM: Double? = null,
        inside: Boolean = false,
    ) = RouteRow(summary, inside, LonLatPoint(10.0, 60.0), 0, emptyList(), awayM)

    private fun said(facts: List<RouteFact>) = facts.joinToString(" · ") { it.text }.replace('\u00a0', ' ')

    @Test
    fun `a listed network shows the mapped length without removing boat crossings twice`() {
        val body =
            routeBody("a") {
                put("shape", "sections").put("sections", 4).put("mapped_m", 7100)
                put("crossing", "part").put("crossing_m", 1000)
                remove("length_m")
            }
        val row = RoutesJson.page(searchBody(listOf(body)))!!.rows.single()
        assertEquals("7,1 km · 4 deler", said(words().listFacts(row.summary.copy(grade = null, gradeState = "ungraded"), false)))
    }

    @Test
    fun `a route is called by its name, its number or what one does on it`() {
        assertEquals("Sti til toppen", words().title(line.copy(name = "Sti_til_toppen")))
        assertEquals("Rute 12a", words().title(line.copy(label = RouteLabel.NUMBERED, name = null, number = "12a")))
        assertEquals("Løype uten navn", words().title(line.copy(label = RouteLabel.UNNAMED, name = null, activity = RouteActivity.SKIING)))
        assertEquals("Båtoverfart", words().title(line.copy(label = RouteLabel.UNNAMED, name = null, crossing = "all")))
        assertEquals("Sti uten navn", words().titleOnMap(null, null, "walking", boat = false))
        val local = line.copy(name = null, label = RouteLabel.UNNAMED, place = "Sletta")
        assertEquals("Sti ved Sletta", words().title(local))
        assertEquals(local, RoutesJson.summaryOf(RoutesJson.write(local)))
        assertEquals("Ski trail near Sletta", words("en").titleOnMap(null, null, "skiing", boat = false, place = "Sletta"))
        assertEquals("Båtoverfart", words().titleOnMap(null, null, "walking", boat = true, place = "Sletta"))
    }

    @Test
    fun `a numbered route is asked for by the server's own word`() {
        assertEquals("Rute 12a", words("en").askedText("Route 12a"))
        assertEquals("Rute 12", words("es").askedText("ruta 12"))
        assertEquals("Route des Alpes", words("en").askedText("Route des Alpes"))
        assertEquals("Vannstien 2", words("en").askedText("Vannstien 2"))
    }

    @Test
    fun `a length is told without the boat, and a boat crossing has none`() {
        assertEquals("Gåtur · 4,2 km", said(words().facts(row(line), null)))
        assertEquals("Gåtur · 3,2 km uten båt", said(words().facts(row(line.copy(crossing = "part", crossingM = 1000.0)), null)))
        assertEquals("Båtoverfart", said(words().facts(row(line.copy(crossing = "all", grade = "easy", gradeState = "graded")), null)))
    }

    @Test
    fun `a grade is told by its hardest part`() {
        fun grade(state: String) = said(words().facts(row(line.copy(lengthM = null, grade = "demanding", gradeState = state)), null))
        assertEquals("Gåtur · Krevende", grade("graded"))
        assertEquals("Gåtur · Krevende på det vanskeligste", grade("mixed"))
        assertEquals("Gåtur · Krevende, deler er ikke gradert", grade("partial"))
        assertEquals("Gåtur", grade("not_understood"))
    }

    @Test
    fun `one elsewhere says how far away it is, in whole kilometres from ten`() {
        assertEquals("Gåtur · 4,2 km · 42 km unna", said(words().facts(row(line, awayM = 42_400.0), null)))
        assertEquals("Gåtur · 4,2 km · 9,9 km unna", said(words().facts(row(line, awayM = 9_900.0), null)))
    }

    @Test
    fun `an outing says how far its start is, or that it passes through`() {
        val outing = line.copy(outing = true, totalM = 8400.0, finish = RouteFinish.RETURN_SAME_WAY, start = LonLatPoint(10.0, 60.0))
        assertEquals("Gåtur · 8,4 km · Tur–retur · 560 m til start", said(words().facts(row(outing), LonLatPoint(10.01, 60.0))))
        assertEquals("Gåtur · 8,4 km · Tur–retur · Går gjennom området", said(words().facts(row(outing), null)))
        assertEquals("Gåtur · 8,4 km · Tur–retur", said(words().facts(row(outing, inside = true), null)))
    }

    private fun preview(
        summary: RouteSummary,
        parts: List<RoutePart> = emptyList(),
        restrictions: List<String> = emptyList(),
    ) = RoutePreview(
        "7",
        summary,
        "visited",
        "parking",
        restrictions,
        null,
        emptyList(),
        emptyList(),
        parts,
        RouteNotice("©", "", "", null),
    )

    private fun part(follow: Boolean) =
        RoutePart(1, RouteShape.LINE, 900.0, null, null, follow, "catalogue.follow.too_short".takeIf { !follow }, emptyList())

    @Test
    fun `that the whole cannot be followed is not said where a part can`() {
        val loose = line.copy(shape = RouteShape.SECTIONS, sections = 3, follow = false, followReason = "catalogue.follow.sections")
        assertEquals(
            "Ruten består av deler som ikke henger sammen, og er for lang til å kunne følges ennå.",
            words().whyNot(preview(loose, listOf(part(follow = false)))),
        )
        assertNull(words().whyNot(preview(loose, listOf(part(follow = true)))))
        assertEquals("Ruten er for kort til å kunne følges.", words().whyNot(preview(loose), part(follow = false)))
        assertNull(words().whyNot(preview(line)))
        val unknown = line.copy(follow = false, followReason = "catalogue.follow.new_reason")
        assertEquals("Rutene er ikke tilgjengelige akkurat nå.", words().whyNot(preview(unknown)))
    }

    @Test
    fun `a part says which it is, and its route's marking`() {
        val loose = line.copy(shape = RouteShape.SECTIONS, sections = 7, marking = "unmarked")
        assertEquals("Del 2 av 7 · Ikke merket", said(words().facts(part(follow = true), loose)))
        assertEquals("900\u00a0m", words().previewLength(preview(loose), part(follow = true)))
    }

    @Test
    fun `the line under an open preview's name leaves the length and the distance to where they stand`() {
        val outing = line.copy(outing = true, totalM = 8400.0, start = LonLatPoint(10.0, 60.0), finish = RouteFinish.RETURN_SAME_WAY)
        val from = LonLatPoint(10.01, 60.0)
        assertEquals("Gåtur · 8,4 km · Tur–retur · 560 m til start", said(words().facts(outing, from, withLength = true)))
        assertEquals("Gåtur · Tur–retur", said(words().facts(outing, null, withLength = false)))
        assertEquals("Gåtur · Delvis merket", said(words().facts(line.copy(marking = "partly"), null, withLength = false)))
    }

    @Test
    fun `the distance in the open preview is of the way gone or of all the stretches, never a guessed sum`() {
        val outing = preview(line.copy(outing = true, totalM = 8600.0, finish = RouteFinish.RETURN_SAME_WAY))
        assertEquals("8.6\u00a0km", words("en").previewLength(outing, null))
        for (shape in listOf(RouteShape.NETWORK, RouteShape.SECTIONS, RouteShape.UNCLEAR)) {
            val route = preview(line.copy(shape = shape))
            assertNull(words().previewLength(route, null))
            val mapped = route.copy(mappedM = 60862)
            assertEquals("60,9\u00a0km", words("nb").previewLength(mapped, null))
            assertEquals("60,9\u00a0km", words("nn").previewLength(mapped, null))
            assertEquals("60.9\u00a0km", words("en").previewLength(mapped, null))
            assertEquals("60,9\u00a0km", words("es").previewLength(mapped, null))
        }
    }

    @Test
    fun `only restrictions with words are shown`() {
        assertEquals(listOf("Hund i bånd"), words().restrictions(preview(line, restrictions = listOf("dogs_on_leash", "unheard_of"))))
        assertEquals(listOf("Går et stykke med båt."), words().restrictions(preview(line.copy(crossing = "part"))))
    }

    @Test
    fun `under Follow stands how far it is, that an outing ends elsewhere, and from afar that the line is straight`() {
        val outing = preview(line.copy(outing = true, start = LonLatPoint(10.0, 60.0), finish = RouteFinish.ONE_WAY))
        assertEquals("Start ved parkering, sjekket på stedet.", words().start(outing))
        assertEquals("Du ender et annet sted.", words().going(outing, null))
        assertEquals("170\u00a0m til start. Du ender et annet sted.", words().going(outing, LonLatPoint(10.003, 60.0)))
        assertEquals(
            "11,1\u00a0km til start. Du ender et annet sted. Avstanden er i luftlinje, og vi viser ikke veien dit.",
            words().going(outing, LonLatPoint(10.2, 60.0)),
        )
        // Nobody follows it, so where it ends is no news.
        assertNull(words().going(outing.copy(summary = outing.summary.copy(follow = false)), null))

        // A marked route has no start of its own to go to: it is joined where it is nearest.
        val marked = preview(line).copy(lines = listOf(listOf(LonLatPoint(10.0, 60.0), LonLatPoint(10.0, 60.1))))
        assertNull(words().start(marked))
        assertNull(words().going(marked, null))
        assertEquals("170\u00a0m til ruten.", words().going(marked, LonLatPoint(10.003, 60.05)))
    }

    @Test
    fun `the heading says how many and where`() {
        fun heading(
            rows: Int,
            total: Int?,
            inArea: Int? = null,
            middle: Boolean = false,
        ) = words("en").heading(RouteFinderState(rows = List(rows) { row(line) }, total = total, inArea = inArea, middle = middle))
        assertEquals("1,234 routes in this area", heading(50, 1234))
        assertEquals("1 route in the middle of the map", heading(1, 1, middle = true))
        assertEquals("3 routes in this area", heading(5, 5, inArea = 3))
        assertEquals("5 routes elsewhere", heading(5, 5, inArea = 0))
        assertNull(heading(0, 0))
    }

    @Test
    fun `a favourite says what is true of the ground and how far its start is, never what a search would`() {
        val outing = line.copy(outing = true, totalM = 8400.0, finish = RouteFinish.RETURN_SAME_WAY, start = LonLatPoint(10.0, 60.0))
        assertEquals("Gåtur · 8,4 km · Tur–retur · 560 m til start", said(words().favourite(outing, LonLatPoint(10.01, 60.0))))
        // Without a position nothing is said of the way there, and nothing of passing through.
        assertEquals("Gåtur · 8,4 km · Tur–retur", said(words().favourite(outing, null)))
    }

    @Test
    fun `one that is gone is called by the name or number it had`() {
        assertEquals("Sti til toppen", words().gone("Sti_til_toppen", "12"))
        assertEquals("Rute 12", words().gone(null, "12"))
        assertEquals("Strekning uten navn", words().gone(null, null))
    }
}
