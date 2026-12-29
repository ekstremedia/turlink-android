package no.turlink.app.ui.warnings

import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import no.turlink.app.R
import no.turlink.app.warnings.MET_LICENCE
import no.turlink.app.warnings.Source
import no.turlink.app.warnings.areaJson
import no.turlink.app.warnings.json
import no.turlink.app.warnings.metJson
import no.turlink.app.warnings.metText
import no.turlink.app.warnings.savedAvalanche
import no.turlink.app.warnings.savedHazard
import no.turlink.app.warnings.textsJson
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The warnings' dialog as a person reads and presses it (map-screen R52). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp")
class WarningDialogTest : WarningDialogHarness() {
    private fun string(
        id: Int,
        vararg args: Any,
    ) = ApplicationProvider.getApplicationContext<Context>().getString(id, *args)

    private fun here(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).assertExists()

    private fun gone(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true).assertDoesNotExist()

    private fun says(text: String) = assertTrue("\"$text\" is not in: ${written()}", flat(text) in written())

    private fun neverSays(text: String) = assertTrue("\"$text\" is in: ${written()}", flat(text) !in written())

    private fun says(
        id: Int,
        vararg args: Any,
    ) = says(string(id, *args))

    private fun neverSays(id: Int) = neverSays(string(id))

    /** Every text in the source's warning, however deep; its codes, the addresses of its pictures and the times are not. */
    private fun sent(
        value: Any?,
        key: String = "",
    ): List<String> =
        when (value) {
            is String -> listOfNotNull(flat(value).takeUnless { NOT_TEXT.containsMatchIn(key) || it.isEmpty() })
            is JSONArray -> (0 until value.length()).flatMap { sent(value.get(it), key) }
            is JSONObject ->
                value
                    .keys()
                    .asSequence()
                    .toList()
                    .flatMap { sent(value.get(it), it) }
            else -> emptyList()
        }

    private fun everyTextOf(
        warning: JSONObject,
        atLeast: Int,
    ) {
        val texts = sent(warning)
        assertTrue("only ${texts.size} texts", texts.size >= atLeast)
        val written = written()
        val empty = emptyParts(warning)
        val missing = texts.filter { it !in empty && it !in written }
        assertEquals("not on screen", emptyList<String>(), missing)
    }

    /** The names in the mountain weather that have no value to go with them, which are not listed. */
    private fun emptyParts(warning: JSONObject): Set<String> {
        fun JSONObject.list(name: String): List<JSONObject> {
            val values = optJSONArray(name) ?: return emptyList()
            return (0 until values.length()).map { values.getJSONObject(it) }
        }

        fun JSONObject.empty() = isNull("Value") || getString("Value").isEmpty()
        val types = warning.optJSONObject("MountainWeather")?.list("MeasurementTypes").orEmpty()
        val bare = types.filter { type -> type.list("MeasurementSubTypes").all { it.empty() } }
        val parts = types.flatMap { it.list("MeasurementSubTypes") }.filter { it.empty() }
        return (bare + parts).map { it.getString("Name") }.toSet()
    }

    private fun everyAvalancheText(language: String) {
        screen()
        one(Source.AVALANCHE, 3003)
        // NVE's name of the warning's own level is said in our words at the top.
        everyTextOf(savedAvalanche(language).apply { remove("DangerLevelName") }, atLeast = 40)
    }

    @Test
    fun `R52 every text NVE sends of an avalanche warning is on screen`() = everyAvalancheText("nb")

    @Test
    @Config(qualifiers = "en-w360dp-h800dp")
    fun `R52 every text NVE sends is on screen in English too, which says that parts may be Norwegian`() {
        everyAvalancheText("en")
        says(R.string.warnings_english)
    }

    @Test
    fun `R52 every text NVE sends of a flood and of a landslide warning is on screen`() {
        screen()
        one(Source.FLOOD, FLOOD)
        everyTextOf(savedHazard("flood-nb"), atLeast = 15)
        one(Source.LANDSLIDE, LANDSLIDE)
        everyTextOf(savedHazard("landslide-nb"), atLeast = 15)
    }

    @Test
    fun `every field MET sends is on screen, with the event's and the level's names in ours`() {
        screen()
        one(Source.WEATHER, "a")
        val all = metText()
        val inOurWords = setOf("id", "event", "certainty", "from", "to", "ending", "web")
        for (field in all.keys().asSequence().filterNot { it in inOurWords || all.get(it) is Number }) {
            says(all.getString(field))
        }
        says(R.string.warnings_weather_likely)
        says(R.string.warnings_height_between, "200", "600")
        compose.onNodeWithTag("map-warning-level").assertTextContains("Skogbrannfare 2: Gult nivå")
    }

    @Test
    fun `an event, a level and fields nobody knows are said as they came and do not disappear`() {
        server.met = listOf(metJson("a", "event" to "sandstorm", "level" to 9))
        server.texts["weather/nb"] = textsJson(metText("event" to "sandstorm", "level" to 9, "dust" to "Mye støv"))
        val flood = savedHazard("flood-nb").put("NewField", "Noe nytt").put("ActivityLevel", "7")
        server.texts["flood/nb"] = textsJson(flood)
        screen()

        one(Source.WEATHER, "a")
        compose.onNodeWithTag("map-warning-level").assertTextContains("ukjent nivå", substring = true)
        says("Mye støv")
        says("sandstorm")
        one(Source.FLOOD, FLOOD)
        compose.onNodeWithTag("map-warning-level").assertTextContains("Flomfare 7: Ukjent")
        says("Noe nytt")
        says("ActivityLevel")
        open(SheetView.All)
        here("map-warning-weather-a")
        here("map-warning-area-$FLOOD")
    }

    @Test
    fun `NVE's and MET's words are marked as Norwegian for TalkBack, and ours are not`() {
        screen()
        one(Source.AVALANCHE, 3003)
        assertEquals(listOf("nb"), languagesOf(savedAvalanche().getString("MainText")))
        assertEquals(emptyList<String>(), languagesOf(string(R.string.warnings_safe)))
        one(Source.WEATHER, "a")
        assertEquals(listOf("nb"), languagesOf(metText().getString("description")))
    }

    @Test
    @Config(qualifiers = "en-w360dp-h800dp")
    fun `in English NVE's and MET's words are marked as English, and a flood's area as Norwegian`() {
        screen()
        one(Source.AVALANCHE, 3003)
        assertEquals(listOf("en"), languagesOf(savedAvalanche("en").getString("MainText")))
        one(Source.FLOOD, FLOOD)
        assertEquals(listOf("nb"), languagesOf("deler av Sør-Norge"))
        open(SheetView.All)
        assertEquals(listOf("en"), languagesOf("Parts of Østlandet"))
    }

    @Test
    fun `R52 the list has every source, MET's first, each row with its level in words or numbers`() {
        screen()
        open(SheetView.All)
        compose.onNodeWithTag("map-warning-region-3003").assertTextContains("Betydelig")
        compose.onNodeWithTag("map-warning-region-3001").assertTextContains("Ukjent")
        compose.onNodeWithTag("map-warning-area-$FLOOD").assertTextContains("Gult nivå")
        compose.onNodeWithTag("map-warning-area-$LANDSLIDE").assertTextContains("Rødt nivå")
        compose.onNodeWithTag("map-warning-weather-a").assertTextContains("Skogbrannfare 2: Gult nivå")
        compose.onNodeWithTag("map-warning-weather-b").assertTextContains("Mye regn 3: Oransje nivå")
        says(R.string.warnings_weather_later)
        val tops =
            listOf("weather", "flood", "landslide", "avalanche").map {
                compose
                    .onNodeWithTag("map-warning-$it", useUnmergedTree = true)
                    .fetchSemanticsNode()
                    .positionInRoot.y
            }
        assertEquals(tops.sorted(), tops)
        // The highest level of the day first.
        val regions =
            listOf("3003", "3028", "3001").map {
                compose
                    .onNodeWithTag("map-warning-region-$it")
                    .fetchSemanticsNode()
                    .positionInRoot.y
            }
        assertEquals(regions.sorted(), regions)
    }

    @Test
    fun `R52 a source that is not available is said so, never that there is no warning`() {
        server.change = { list ->
            val sources = list.getJSONObject("sources")
            sources.put("flood", json("state" to "unavailable"))
            sources.put("weather", json("state" to "unavailable"))
            list.put("avalanche", JSONArray())
        }
        server.landslide = emptyList()
        screen()

        open(SheetView.All)
        says(R.string.warnings_flood_unavailable)
        says(R.string.warnings_weather_unavailable)
        says(R.string.warnings_unavailable)
        neverSays(R.string.warnings_flood_none)
        neverSays(R.string.warnings_weather_none)
        // The source that did answer may say none, of its own day.
        says(R.string.warnings_landslide_none)
        says(R.string.warnings_safe)

        for ((source, id) in listOf(Source.AVALANCHE to "3003", Source.FLOOD to "$FLOOD", Source.WEATHER to "a")) {
            one(source, id)
            here("map-warning-unavailable")
            gone("map-warning-gone")
            says(R.string.warnings_safe)
        }

        open(SheetView.Here(listOf(Item(Source.FLOOD, "$FLOOD"), Item(Source.AVALANCHE, "3003"))))
        compose.onNodeWithTag("map-warning-here-flood-$FLOOD").assertTextContains(string(R.string.warnings_flood_unavailable))
        compose.onNodeWithTag("map-warning-here-avalanche-3003").assertTextContains(string(R.string.warnings_unavailable))
        neverSays(R.string.warnings_gone)
    }

    @Test
    fun `R52 a day with no forecast and an old list say that it cannot be told`() {
        server.change = { list ->
            val old = "2026-12-24T09:00:00.000Z"
            list.getJSONObject("sources").put("flood", json("state" to "old", "fetched" to old, "shapes" to "f10d"))
        }
        screen()
        open(SheetView.All)

        press("map-warning-sheet-day-2")

        compose.onNodeWithTag("map-warning-sheet-day-2").assertIsSelected()
        here("map-warning-unknown")
        says(R.string.warnings_note_no_day)
        compose.onNodeWithTag("map-warning-region-3003").assertTextContains("Ukjent")
        says(R.string.warnings_flood_untold)
        neverSays(R.string.warnings_flood_none)
        here("map-warning-old")
        says(R.string.warnings_flood_old, "tor. 24. des., 10:00")
        compose.onNodeWithText("Varsom.no").assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `R52 a region with no warning cannot be told, and a level with no text says the text cannot be had`() {
        server.texts["avalanche/nb"] = textsJson(savedToday().first { it.getInt("RegionId") == 3001 })
        screen()

        one(Source.AVALANCHE, 3099)
        here("map-warning-unknown")
        says(R.string.warnings_unknown_region)
        gone("map-warning-no-text")

        one(Source.AVALANCHE, 3003)
        here("map-warning-no-text")
        says(R.string.warnings_no_text)
        compose.onNodeWithTag("map-warning-level").assertTextContains("Faregrad 3: Betydelig")
        here("map-warning-varsom")
    }

    @Test
    fun `R52 a warning missing from a current list is replaced or run out, one that lapsed cannot be told`() {
        server.change = { list ->
            val old = "2026-12-20T12:00:00.000Z"
            list.getJSONObject("sources").put("weather", json("state" to "old", "fetched" to old, "shapes" to "e7"))
        }
        server.met = listOf(metJson("a"), metJson("c", "from" to "2026-12-20T06:00:00.000Z", "to" to null))
        screen()

        one(Source.FLOOD, 999)
        here("map-warning-gone")
        says(R.string.warnings_gone)
        gone("map-warning-level")

        one(Source.WEATHER, "c")
        here("map-warning-lapsed")
        gone("map-warning-gone")

        open(SheetView.Here(listOf(Item(Source.WEATHER, "c"), Item(Source.FLOOD, "999"))))
        compose.onNodeWithTag("map-warning-here-weather-c").assertTextContains(string(R.string.warnings_weather_lapsed))
        compose.onNodeWithTag("map-warning-here-flood-999").assertTextContains(string(R.string.warnings_gone))
    }

    @Test
    fun `R52 a level in the list that differs from an older text's stands over it, and says so`() {
        server.change = {
            it
                .getJSONArray("avalanche")
                .getJSONObject(0)
                .getJSONObject("levels")
                .put("3003", 4)
        }
        server.texts["avalanche/nb"] = textsJson(savedAvalanche(), fetched = "2026-12-24T09:00:00.000Z")
        screen()

        one(Source.AVALANCHE, 3003)

        compose.onNodeWithTag("map-warning-level").assertTextContains("Faregrad 4: Stor")
        here("map-warning-changed")
        says(R.string.warnings_level_changed, "tor. 24. des., 10:00")
        says(savedAvalanche().getString("MainText"))
    }

    @Test
    fun `R52 a warning with no area on the map says so, and until when it holds where it has no text`() {
        server.flood = listOf(areaJson(1, level = 3, area = "Et sted"))
        server.texts.remove("flood/nb")
        screen()

        one(Source.FLOOD, 1)

        here("map-warning-mapless")
        says(R.string.warnings_area_not_shown)
        says(R.string.warnings_valid, "tor. 24. des., 07:00", "fre. 25. des., 06:59")
        here("map-warning-no-text")
    }

    @Test
    fun `Back returns from a warning to the list, scrolled where it was, and then closes the dialog`() {
        screen()
        open(SheetView.All)
        press("map-warning-region-3028")
        here("map-warning-level")

        back()

        here("map-warning-region-3028")
        val range = compose.onNodeWithTag("map-warning").fetchSemanticsNode()
        assertTrue(range.config[SemanticsProperties.VerticalScrollAxisRange].value() > 0f)

        back()

        compose.onNode(isDialog()).assertDoesNotExist()
        assertNull(state.view)
    }

    @Test
    fun `All warnings goes back to the list, and the cross closes`() {
        screen()
        open(SheetView.Here(listOf(Item(Source.FLOOD, "$FLOOD"), Item(Source.LANDSLIDE, "$LANDSLIDE"))))
        press("map-warning-here-flood-$FLOOD")
        press("map-warning-all")
        assertEquals(SheetView.All, state.view)

        compose.onNodeWithContentDescription(string(R.string.nav_close)).assertHeightIsAtLeast(48.dp).performClick()
        compose.waitForIdle()

        assertNull(state.view)
        compose.onNode(isDialog()).assertDoesNotExist()
    }

    @Test
    fun `what is pressed is at least 48 dp high`() {
        screen()
        one(Source.AVALANCHE, 3003)
        for (tag in listOf("map-warning-all", "map-warning-sheet-day-0", "map-warning-varsom")) {
            compose.onNodeWithTag(tag).assertHeightIsAtLeast(48.dp)
        }
        open(SheetView.All)
        for (tag in listOf("map-warning-region-3003", "map-warning-area-$FLOOD", "map-warning-weather-a")) {
            compose.onNodeWithTag(tag).assertHeightIsAtLeast(48.dp)
        }
    }

    @Test
    @Config(qualifiers = "nb-w360dp-h800dp", fontScale = 2f)
    fun `with double text the three days stand one over the other and are still chosen`() {
        screen()
        open(SheetView.All)
        val tops =
            (0..2).map {
                compose
                    .onNodeWithTag("map-warning-sheet-day-$it")
                    .fetchSemanticsNode()
                    .positionInRoot.y
            }
        assertEquals(tops.sorted().distinct(), tops)
        press("map-warning-sheet-day-1")
        compose.onNodeWithTag("map-warning-sheet-day-1").assertIsSelected().assertHeightIsAtLeast(48.dp)
        assertEquals(1, state.day)
    }

    @Test
    fun `links open the source's own pages, and nothing opens by itself`() {
        screen()
        one(Source.AVALANCHE, 3003)
        assertTrue(opened.isEmpty())

        press("map-warning-varsom")
        assertEquals(
            "https://www.varsom.no/snoskred/varsling/varsel/Nordenski%C3%B6ld%20Land/2026-12-24",
            opened.last(),
        )

        one(Source.FLOOD, FLOOD)
        press("map-warning-varsom")
        assertEquals("https://www.varsom.no/flom-og-jordskred/varsling/?date=2026-12-24", opened.last())

        one(Source.WEATHER, "a")
        press("map-warning-met")
        assertEquals("https://www.met.no/vaer-og-klima/eksempel", opened.last())
        compose.onNodeWithText(string(R.string.warnings_weather_licence)).performScrollTo().performClick()
        assertEquals(MET_LICENCE, opened.last())
    }

    @Test
    fun `each source is credited where its words are, and no other`() {
        screen()
        one(Source.FLOOD, FLOOD)
        says(R.string.map_warnings_credit_flood)
        neverSays(R.string.map_warnings_credit)
        neverSays(R.string.warnings_weather_credit)
        gone("map-warning-met")

        one(Source.WEATHER, "a")
        says(R.string.warnings_weather_credit)
        says(R.string.warnings_weather_changed)
        gone("map-warning-varsom")
    }

    @Test
    fun `the close button is named`() {
        screen()
        open(SheetView.All)
        compose.onNodeWithContentDescription(string(R.string.nav_close)).assertContentDescriptionEquals("Lukk")
    }

    @Test
    fun `a press beside the card closes, and one on it does not`() {
        screen()
        open(SheetView.All)

        compose.onNodeWithText(string(R.string.warnings_title)).performTouchInput { click() }
        compose.waitForIdle()
        assertEquals(SheetView.All, state.view)

        compose.onNode(isDialog()).performTouchInput { click(Offset(2f, 2f)) }
        compose.waitForIdle()
        assertNull(state.view)
    }

    private companion object {
        /** Keys whose values are not texts: NVE's numbers, its times and the addresses of its pictures. */
        val NOT_TEXT = Regex("^Id$|Time$|^Valid|Url$")
    }
}
