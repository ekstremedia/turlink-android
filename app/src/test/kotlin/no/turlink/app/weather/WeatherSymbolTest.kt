package no.turlink.app.weather

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigDecimal

/**
 * The weather's symbols, held to the web's drawings of all 83 of MET's codes (R46). `weather-symbols.json` is the web's own file,
 * copied by `scripts/sync-core-cases.sh`: each shape once, with its paint and its numbers, and for each code the shapes it is
 * made of, in the order they are drawn.
 */
class WeatherSymbolTest {
    private val design =
        JSONObject(
            javaClass.classLoader!!
                .getResourceAsStream("weather-symbols.json")!!
                .use { it.readBytes().decodeToString() },
        )

    /** How the web's stylesheet paints each shape, in the file's words. */
    private fun paint(paint: Paint) =
        when (paint) {
            Paint.SUN -> "fill=sun"
            Paint.BOLT -> "fill=sun stroke=sun 0.8 - round"
            Paint.MOON -> "fill=moon"
            Paint.CLOUD -> "fill=cloud"
            Paint.RAYS -> "stroke=sun 2 round -"
            Paint.FOG -> "stroke=cloud 2.2 round -"
            Paint.DROP -> "stroke=rain 2.3 round -"
            Paint.FLAKE -> "stroke=snow 1.5 round -"
        }

    private fun number(value: String) = BigDecimal(value).stripTrailingZeros().toPlainString()

    /** A path or a transform as its words and numbers, so that `14.0` and `14` are the same drawing. */
    private fun tokens(data: String) =
        Regex("[a-z]+|-?(?:\\d+(?:\\.\\d+)?|\\.\\d+)", RegexOption.IGNORE_CASE)
            .findAll(data)
            .joinToString(" ") { if (it.value.first().isLetter()) it.value else number(it.value) }

    private fun geometry(
        path: String,
        placed: Placed?,
    ): String {
        // The eight rays of a sun are the same sun from whichever one the drawing begins.
        val segments = path.split("M").filter { it.isNotEmpty() }
        val data = if (segments.size > 7) "M" + segments.sorted().joinToString("M") else path
        val moved = placed?.let { "translate(${it.x} ${it.y}) scale(${it.scale})" }.orEmpty()
        return tokens("$moved $data")
    }

    private fun words(shape: Shape): String {
        val circle = shape.circle
        val drawn =
            if (circle != null) {
                "circle ${listOf(circle.x, circle.y, circle.r).joinToString(" ") { number(it.toString()) }}"
            } else {
                geometry(shape.path, shape.placed)
            }
        return "${paint(shape.paint)}: $drawn"
    }

    private fun shapes(drawing: Drawing): List<String> {
        val cut = drawing.cut?.let { "cut ${geometry(CLOUD_PATH, it.placed)} ${number(it.width.toString())}" }
        return listOfNotNull(cut) + drawing.behind.map { "behind ${words(it)}" } + drawing.front.map(::words)
    }

    @Test
    fun `R46 every one of MET's 83 codes is the web's drawing`() {
        val symbols = design.getJSONObject("symbols")
        val parts = design.getJSONArray("parts")
        assertEquals(83, symbols.length())
        for (code in symbols.keys()) {
            val expected = symbols.getString(code).split(" ").map { parts.getString(it.toInt()) }
            assertEquals(code, expected, shapes(drawSymbol(code)!!))
        }
    }

    @Test
    fun `a code that is not one of MET's has no drawing`() {
        for (code in listOf(null, "", "hail", "rain_day\"><script>", "clearsky_noon", "constructor")) {
            assertNull(code, drawSymbol(code))
        }
    }
}
