package no.turlink.app.ui.map

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import no.turlink.app.R
import no.turlink.app.recording.LatLon
import no.turlink.app.sync.Reply
import no.turlink.app.ui.warnings.Item
import no.turlink.app.ui.warnings.MadeUpWarnings
import no.turlink.app.ui.warnings.SheetView
import no.turlink.app.warnings.NOW
import no.turlink.app.warnings.OfflineWarningsApi
import no.turlink.app.warnings.Source
import no.turlink.app.warnings.WarningLanguage
import no.turlink.app.warnings.WarningsApi
import no.turlink.app.warnings.areaJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

private const val PHONE = "nb-w360dp-h800dp-xhdpi"
private const val SIDE = "nb-w800dp-h360dp-land-xhdpi"
private const val TABLET = "nb-w840dp-h1200dp-xhdpi"
private const val WAIT_MS = 10_000L

/**
 * The warnings on the map beyond the areas themselves (map-screen R52): the layers panel's group, the notes, the passing
 * message, NVE's credit and the press, over the real panes, model and client with a made-up server. Its pictures are in
 * `app/build/warnings-pictures/`, named `map-*`. The areas themselves are drawn by MapLibre, which no test here has.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = PHONE)
class WarningsOnMapTest : MapPaneHarness() {
    private val made = MadeUpWarnings()
    private var answers: WarningsApi = made

    /** Every request the client made, as it left. */
    private val asked = CopyOnWriteArrayList<String>()
    private val context: Application = ApplicationProvider.getApplicationContext()

    override fun warningsApi(): WarningsApi =
        object : WarningsApi {
            override suspend fun list(etag: String?): Reply {
                asked += "list"
                return answers.list(etag)
            }

            override suspend fun shapes(hash: String): Reply {
                asked += "shapes $hash"
                return answers.shapes(hash)
            }

            override suspend fun texts(
                source: Source,
                language: WarningLanguage,
                etag: String?,
            ): Reply {
                asked += "texts ${source.wire}"
                return answers.texts(source, language, etag)
            }
        }

    @Before
    fun theDayOfTheWarnings() {
        clock.ms = NOW
    }

    private fun words(id: Int) = context.getString(id)

    private fun switches(
        avalanche: Boolean = false,
        flood: Boolean = false,
        landslide: Boolean = false,
    ) = change { model.update { it.copy(avalanche = avalanche, flood = flood, landslide = landslide) } }

    private fun openLayers() = change { model.setLayers(true) }

    private fun count(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size

    /** The client reads its answers on threads of their own and goes on on the main one, which is to be let run. */
    private fun until(what: () -> Boolean) {
        compose.waitUntil(WAIT_MS) {
            shadowOf(Looper.getMainLooper()).idle()
            what()
        }
        compose.waitForIdle()
    }

    private fun there(tag: String) = until { count(tag) > 0 }

    private fun away(tag: String) = until { count(tag) == 0 }

    private fun row(tag: String) = compose.onNodeWithTag(tag).performScrollTo()

    private fun pressRow(tag: String) {
        row(tag).performClick()
        compose.waitForIdle()
    }

    private fun texts(node: SemanticsNode): List<String> =
        node.config
            .getOrNull(SemanticsProperties.Text)
            .orEmpty()
            .map { it.text } + node.children.flatMap(::texts)

    /** Every text under [tag], with what is scrolled out of sight. */
    private fun written(tag: String) = texts(drawn(tag).fetchSemanticsNode()).joinToString(" | ")

    private fun drawnAvalanche() = warnedMap?.picture?.areas?.get(Source.AVALANCHE)

    @Test
    fun `with every switch off the group is there, shut, and nothing is asked`() {
        screen()
        openLayers()

        listOf("map-layer-avalanche", "map-layer-flood", "map-layer-landslide").forEach { drawn(it).assertExists() }
        row("map-warning-day-0").assertIsNotEnabled()
        row("map-warning-list").assertIsNotEnabled()
        // Between the trips and the details.
        assertTrue(bounds("map-layer-heatmap").bottom <= bounds("map-layer-avalanche").top)
        assertTrue(bounds("map-warning-list").bottom <= bounds("map-layer-paths").top)
        assertEquals(emptyList<String>(), asked.toList())
        assertEquals(0, count("map-warnings-note"))
        assertEquals(0, count("map-warnings-fetching"))
    }

    @Test
    fun `a switch is kept, asks for the warnings and opens the day row and the list`() {
        screen()
        openLayers()

        pressRow("map-layer-avalanche")
        until { drawnAvalanche() != null }

        assertTrue(model.settings.value.avalanche)
        assertEquals("list", asked.first())
        row("map-warning-day-2").assertIsEnabled()
        assertEquals(listOf(3, 2), drawnAvalanche()?.map { it.level })

        pressRow("map-warning-day-2")
        assertEquals(2, model.warnings.sheet.day)
        // No forecast that day: every region is unknown, and it is said.
        until { drawnAvalanche()?.all { it.level == -1 } == true }
        there("map-warnings-note")
        assertTrue(words(R.string.warnings_note_no_day) in written("map-warnings-note"))

        pressRow("map-warning-list")
        there("map-warning")
        assertTrue(
            model.ui.value.layers
                .not(),
        )
        assertEquals(SheetView.All, model.warnings.sheet.view)
    }

    @Test
    fun `the day is not remembered and the switches are`() {
        screen()
        switches(flood = true)
        change { model.warnings.sheet.day = 1 }

        assertEquals(0, MapScreenModel(context).warnings.sheet.day)
        assertTrue(model.settings.value.flood)
    }

    @Test
    fun `where the site has the warnings off nothing of them is shown`() {
        answers =
            object : WarningsApi by OfflineWarningsApi {
                override suspend fun list(etag: String?) = Reply(404)
            }
        screen()
        switches(avalanche = true, flood = true)
        until { warnedMap?.off == true }
        openLayers()

        assertEquals(0, count("map-layer-avalanche"))
        assertEquals(0, count("map-warning-list"))
        assertEquals(0, count("map-warnings-note"))
        assertEquals(0, count("map-warnings-fetching"))
        assertTrue(words(R.string.map_warnings_credit_short) !in written("map-credits-button"))
        assertTrue(
            warnedMap
                ?.picture
                ?.areas
                .orEmpty()
                .isEmpty(),
        )
    }

    @Test
    fun `a layer that cannot be told is noted, with the way to Varsom`() {
        answers = OfflineWarningsApi
        screen()
        switches(avalanche = true, flood = true, landslide = true)
        there("map-warnings-note")

        val note = written("map-warnings-note")
        assertTrue(note, words(R.string.warnings_unavailable) in note)
        assertTrue(note, words(R.string.warnings_flood_unavailable) in note)
        assertTrue(note, words(R.string.warnings_landslide_unavailable) in note)
        // A way to Varsom for each.
        assertEquals(3, texts(drawn("map-warnings-note").fetchSemanticsNode()).count { it == "Varsom.no" })
        assertEquals(0, count("map-warnings-read"))

        switches()
        away("map-warnings-note")
    }

    @Test
    fun `what the map cannot draw is noted, and the list is offered once`() {
        // A flood warning with no outline, and a landslide's too.
        made.flood = listOf(areaJson(525535), areaJson(1))
        made.landslide = listOf(areaJson(525520), areaJson(2))
        screen()
        switches(flood = true, landslide = true)
        there("map-warnings-note")

        val note = written("map-warnings-note")
        assertTrue(note, words(R.string.warnings_flood_no_area) in note)
        assertTrue(note, words(R.string.warnings_landslide_no_area) in note)
        assertEquals(1, count("map-warnings-read"))

        press("map-warnings-read")
        there("map-warning")
        assertEquals(SheetView.All, model.warnings.sheet.view)
    }

    @Test
    fun `no warning for the day is said once, in passing`() {
        made.flood = emptyList()
        screen()
        switches(flood = true)
        there("map-warnings-none")
        assertTrue(words(R.string.warnings_flood_none) in written("map-warnings-none"))
        assertEquals(0, count("map-warnings-note"))
        val first = model.ui.value.note

        switches()
        switches(flood = true)
        until { warnedMap?.asked != null }
        assertEquals(
            first?.key,
            model.ui.value.note
                ?.key,
        )

        // Another day is another answer.
        change { model.warnings.sheet.day = 1 }
        assertNotEquals(
            first?.key,
            model.ui.value.note
                ?.key,
        )
    }

    @Test
    fun `being fetched is said after a moment, and goes when the answer is here`() {
        val answer = CompletableDeferred<Unit>()
        answers =
            object : WarningsApi by made {
                override suspend fun list(etag: String?): Reply {
                    answer.await()
                    return made.list(etag)
                }
            }
        screen()
        switches(avalanche = true)

        there("map-warnings-fetching")
        assertEquals(words(R.string.map_warnings_fetching), written("map-warnings-fetching"))
        assertEquals(0, count("map-warnings-note"))

        answer.complete(Unit)
        away("map-warnings-fetching")
    }

    @Test
    fun `NVE is credited while a layer is on, on the line and in the box`() {
        screen()
        assertTrue(words(R.string.map_warnings_credit_short) !in written("map-credits-button"))

        switches(avalanche = true, flood = true)
        until { words(R.string.map_warnings_credit_short) in written("map-credits-button") }

        press("map-credits-button")
        there("map-credits-box")
        assertEquals(2, count("map-credits-warnings"))
        val box = written("map-credits-box")
        assertTrue(box, words(R.string.map_warnings_credit) in box && words(R.string.map_warnings_credit_flood) in box)

        compose.onAllNodesWithTag("map-credits-warnings")[0].performScrollTo().performClick()
        assertEquals("https://www.varsom.no/", shadowOf(compose.activity).nextStartedActivity.dataString)
        compose.onAllNodesWithTag("map-credits-warnings")[1].performScrollTo().performClick()
        assertEquals(
            "https://www.varsom.no/flom-og-jordskred/varsling/",
            shadowOf(compose.activity).nextStartedActivity.dataString,
        )

        switches()
        until { count("map-credits-warnings") == 0 }
    }

    @Test
    fun `a press opens what is warned, and nothing where it closed a panel or while something else is done`() {
        screen()
        switches(avalanche = true, flood = true)
        until { warnedMap?.picture?.areas?.size == 2 }

        fun press(
            lat: Double,
            lon: Double,
            closed: Boolean = false,
            busy: Boolean = false,
        ) = change { warnedMap!!.press(LatLon(lat, lon), closed, busy) }

        press(60.5, 11.5)
        assertNull(model.warnings.sheet.view)
        press(60.5, 10.5, closed = true)
        assertNull(model.warnings.sheet.view)
        press(60.5, 10.5, busy = true)
        assertNull(model.warnings.sheet.view)

        press(60.5, 10.5)
        val both = listOf(Item(Source.AVALANCHE, "3003"), Item(Source.FLOOD, "525535"))
        assertEquals(SheetView.Here(both), model.warnings.sheet.view)
        change { model.warnings.sheet.close() }
        press(60.5, 12.5)
        assertEquals(SheetView.One(Item(Source.AVALANCHE, "3028")), model.warnings.sheet.view)
    }

    @Test
    fun `no request depends on the place, the switches or a hidden zone`() {
        screen()
        switches(avalanche = true)
        until { drawnAvalanche() != null }
        val first = asked.toList()
        assertEquals(listOf("list", "shapes aaa", "shapes f10d", "shapes 511de", "shapes e7"), first)

        change { model.cameraMoved(CameraInfo(LatLon(69.6, 18.9), 9.0, 40.0)) }
        change { model.startPlacing() }
        change { model.confirmPlacing(LatLon(60.5, 10.5)) }
        until { runBlocking { stores.walks.zones() }.isNotEmpty() }
        switches(flood = true, landslide = true)
        switches(avalanche = true, flood = true, landslide = true)
        openLayers()
        pressRow("map-warning-day-1")
        change { model.warnings.sheet.day = 2 }

        assertEquals(first, asked.toList())
    }

    // ------------------------------------------------------------------------------------------------------------------
    // Pictures

    private fun picture(name: String) {
        val folder = File("build/warnings-pictures").apply { mkdirs() }
        for (night in listOf(false, true)) {
            change { dark = night }
            val image = compose.onAllNodes(isRoot()).let { it[it.fetchSemanticsNodes().lastIndex] }.captureToImage()
            File(folder, "map-$name-${if (night) "dark" else "light"}.png")
                .outputStream()
                .use { image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    /** The panel with a layer on; with [pages] also what stands further down. */
    private fun panel(
        name: String,
        large: Boolean = false,
    ) {
        if (large) fontScale = 2f
        screen()
        switches(avalanche = true)
        until { drawnAvalanche() != null }
        openLayers()
        row("map-warning-list")
        picture("panel-$name")
    }

    private fun broken(
        name: String,
        large: Boolean = false,
    ) {
        if (large) fontScale = 2f
        answers =
            object : WarningsApi by made {
                override suspend fun shapes(hash: String) = if (hash == "aaa") Reply(503) else made.shapes(hash)
            }
        made.flood = listOf(areaJson(525535), areaJson(1))
        made.landslide = emptyList()
        screen()
        switches(avalanche = true, flood = true, landslide = true)
        there("map-warnings-note")
        until { warnedMap?.asked?.avalanche?.pending == false }
        change { model.warnings.sheet.day = 0 }
        picture("notes-$name")
    }

    @Test
    fun `picture of the panel`() = panel("phone")

    @Test
    fun `picture of the panel with every switch off`() {
        screen()
        openLayers()
        row("map-warning-list")
        picture("panel-off")
    }

    @Test
    fun `picture of the panel with large text`() = panel("large", large = true)

    @Test
    @Config(sdk = [34], qualifiers = SIDE)
    fun `picture of the panel on its side`() = panel("side")

    @Test
    @Config(sdk = [34], qualifiers = SIDE)
    fun `picture of the panel on its side with large text`() = panel("side-large", large = true)

    @Test
    @Config(sdk = [34], qualifiers = TABLET)
    fun `picture of the panel on a tablet`() = panel("tablet")

    @Test
    fun `picture of the notes`() = broken("phone")

    @Test
    fun `picture of the notes with large text`() = broken("large", large = true)

    @Test
    @Config(sdk = [34], qualifiers = SIDE)
    fun `picture of the notes on its side`() = broken("side")

    @Test
    @Config(sdk = [34], qualifiers = TABLET)
    fun `picture of the notes on a tablet`() = broken("tablet")

    @Test
    fun `picture of the credits`() {
        screen()
        switches(avalanche = true, flood = true, landslide = true)
        until { words(R.string.map_warnings_credit_short) in written("map-credits-button") }
        picture("credits-line")
        press("map-credits-button")
        there("map-credits-box")
        picture("credits-box")
    }

    @Test
    fun `picture of the signs`() {
        val density = context.resources.displayMetrics.density
        val signs =
            listOf(-1, 0, 1, 2, 3, 4, 5).map { signBitmap(Source.AVALANCHE, it, "", density) } +
                listOf(2, 3, 4).map { signBitmap(Source.FLOOD, it, words(R.string.map_warnings_flood), density) } +
                listOf(2, 3, 4).map { signBitmap(Source.LANDSLIDE, it, words(R.string.map_warnings_landslide), density) }
        val gap = 8
        val sheet = Bitmap.createBitmap(signs.sumOf { it.width + gap }, signs.maxOf { it.height } + 2 * gap, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet)
        canvas.drawColor(0xFF8AA07A.toInt())
        var x = gap / 2f
        signs.forEach {
            it.density = Bitmap.DENSITY_NONE
            canvas.drawBitmap(it, x, gap.toFloat(), null)
            x += it.width + gap
        }
        val folder = File("build/warnings-pictures").apply { mkdirs() }
        File(folder, "map-signs.png").outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
