package no.turlink.app.ui.warnings

import no.turlink.app.warnings.Source
import no.turlink.app.warnings.json
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The dialog drawn, for eyes (D62): every kind of warning in light and dark, on a narrow phone at normal and double text, on
 * its side and on a tablet. The pictures are left in `app/build/warnings-pictures/`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp-xhdpi")
class WarningPicturesTest : WarningDialogHarness() {
    private val region = Item(Source.AVALANCHE, "3003")
    private val flood = Item(Source.FLOOD, "$FLOOD")
    private val landslide = Item(Source.LANDSLIDE, "$LANDSLIDE")
    private val report = Item(Source.WEATHER, "a")

    private fun everyKind(
        size: String,
        pages: Int,
    ) {
        screen()
        open(SheetView.All)
        pictures("$size-all", pages)
        open(SheetView.Here(listOf(landslide, region, flood, report)))
        pictures("$size-here")
        open(SheetView.One(region))
        pictures("$size-avalanche", pages * 3)
        open(SheetView.One(flood))
        pictures("$size-flood", pages)
        open(SheetView.One(landslide))
        pictures("$size-landslide", pages)
        open(SheetView.One(report))
        pictures("$size-weather", pages)
    }

    @Test
    fun `on a narrow phone`() = everyKind("phone", 3)

    @Test
    @Config(qualifiers = "nb-w360dp-h800dp-xhdpi", fontScale = 2f)
    fun `with double text`() = everyKind("large", 3)

    @Test
    @Config(qualifiers = "nb-w800dp-h360dp-land-xhdpi")
    fun `on its side`() = everyKind("side", 2)

    @Test
    @Config(qualifiers = "nb-w840dp-h1200dp-xhdpi")
    fun `on a tablet`() = everyKind("tablet", 1)

    @Test
    @Config(qualifiers = "es-w360dp-h800dp-xhdpi", fontScale = 2f)
    fun `in Spanish with double text`() = everyKind("spanish", 2)

    @Test
    fun `what cannot be told`() {
        server.change = { list ->
            list.getJSONObject("sources").put("flood", json("state" to "unavailable"))
            list.getJSONObject("sources").put("landslide", json("state" to "old", "fetched" to "2026-12-24T09:00:00.000Z"))
            list.put("avalanche", org.json.JSONArray())
        }
        server.landslide = emptyList<JSONObject>()
        server.texts.remove("weather/nb")
        screen()
        open(SheetView.All, day = 2)
        pictures("untold-all", 2)
        one(Source.WEATHER, "a")
        pictures("untold-weather", 2)
        one(Source.FLOOD, FLOOD)
        pictures("untold-flood")
        one(Source.AVALANCHE, 3003)
        pictures("untold-avalanche")
    }
}
