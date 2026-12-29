package no.turlink.app.warnings

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import no.turlink.app.R
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

/** What is said of a warning (map-screen R52): the words, and that nothing NVE or MET send is left out. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WarningSaidTest {
    private fun words(tag: String = "en"): WarningWords {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val spoken = Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) }
        val resources = context.createConfigurationContext(spoken).resources
        return WarningWords(tag) { id, args -> resources.getString(id, *args) }
    }

    private fun avalanche(vararg more: Pair<String, Any?>): AvalancheSaid {
        val all = savedAvalanche().apply { more.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) } }
        val text = WarningRead.avalancheTexts(textsJson(all), NOW).warnings.single()
        return words().avalanche(text)
    }

    private fun List<Detail>.of(field: String) = firstOrNull { it.field == field }?.value

    @Test
    fun `R52 an unknown level, event or colour is said as unknown and never as calm`() {
        val words = words()
        assertEquals("Unknown", words.levelName(null))
        assertEquals("Unknown", words.levelName(7))
        assertEquals("Unknown", words.levelName(-1))
        assertEquals("Not assessed", words.levelName(0))
        assertEquals("Weather warning", words.eventName("sandstorm"))
        assertEquals("Weather warning", words.eventName(null))
        assertTrue(words.weatherTitle("sandstorm", 0).contains("unknown level"))
    }

    @Test
    fun `the times are Norway's, as each language writes them`() {
        // 12 00 UTC is 13 00 in Norway in winter.
        assertEquals("tor. 24. des., 13:00", words("nb").times.stamp(NOW))
        assertEquals("tor. 24. des., 13:00", words("nn").times.stamp(NOW).replace("to.", "tor."))
        assertEquals("Thu, Dec 24, 13:00", words("en").times.stamp(NOW))
        assertEquals("torsdag 24. desember", words("nb").times.longDay(TODAY))
        assertEquals("Thursday, December 24", words("en").times.longDay(TODAY))
        assertEquals("Sat 26", words("en").times.thirdDay(AFTER))
    }

    @Test
    fun `R52 NVE's codes for the exposed heights are said, and another code keeps its numbers`() {
        fun heights(
            fill: Int,
            one: Int,
            two: Int,
        ) = avalanche("ExposedHeightFill" to fill, "ExposedHeight1" to one, "ExposedHeight2" to two).more.of("ExposedHeightFill")

        assertEquals("Above 600 m", heights(1, 600, 0))
        assertEquals("Below 600 m", heights(2, 600, 0))
        assertEquals("Above 900 m and below 400 m", heights(3, 400, 900))
        assertEquals("Between 400 and 900 m", heights(4, 900, 400))
        assertEquals("400, 900 m", heights(9, 900, 400))
        assertNull(heights(0, 0, 0))
    }

    @Test
    fun `R52 a field NVE adds is listed, also inside a problem, an advice, the weather and a county`() {
        val all = savedAvalanche()
        all.getJSONArray("AvalancheProblems").getJSONObject(0).put("NewOfProblem", "in a problem")
        all.getJSONArray("AvalancheAdvices").getJSONObject(0).put("NewOfAdvice", "in an advice")
        all.getJSONObject("MountainWeather").put("NewOfWeather", "in the weather")
        all.getJSONArray("CountyList").put(json("Id" to "1", "Name" to "Fylke", "NewOfCounty" to "in a county"))
        all.put("NewOfWarning", "on top").put("NewNumber", 4).put("NewList", array("a/b"))
        val said = words().avalanche(AvalancheText(all))
        val more = said.more.map { it.value }
        for (value in listOf("in a problem", "in an advice", "in the weather", "in a county", "on top", "4", """["a/b"]""")) {
            assertTrue("$value is missing from $more", value in more)
        }
    }

    @Test
    fun `a field that its own place cannot take is listed instead of dropped`() {
        val said =
            avalanche(
                "PublishTime" to "soon",
                "DangerLevel" to "9",
                "AvalancheProblems" to "one large problem",
                "MountainWeather" to "windy",
                "CountyList" to "Svalbard",
            )
        assertEquals("soon", said.more.of("PublishTime"))
        assertEquals("9", said.more.of("DangerLevel"))
        assertEquals("one large problem", said.more.of("AvalancheProblems"))
        assertEquals("windy", said.more.of("MountainWeather"))
        assertEquals("Svalbard", said.more.of("CountyList"))
        assertNull(said.mountain)
    }

    @Test
    fun `R52 an emergency warning heads the page only when NVE has given one`() {
        for (none in listOf("Ikke gitt", "Not given")) {
            val said = avalanche("EmergencyWarning" to none)
            assertNull(said.emergency)
            assertEquals(none, said.more.of("EmergencyWarning"))
        }
        val given = avalanche("EmergencyWarning" to "Meget stor fare")
        assertEquals("Meget stor fare", given.emergency)
        assertNull(given.more.of("EmergencyWarning"))
    }

    @Test
    fun `R52 directions that are not eight are shown as they came`() {
        val all = savedAvalanche()
        all.getJSONArray("AvalancheProblems").getJSONObject(0).put("ValidExpositions", "1100")
        val problem = words().avalanche(AvalancheText(all)).problems.first()
        assertNull(problem.aspects)
        assertEquals("1100", problem.facts.of("ValidExpositions"))
    }

    @Test
    fun `R52 a field NVE adds to a flood warning is listed, also inside an update or a cause`() {
        val all = savedHazard("flood-nb").put("NewOfFlood", "on top")
        all.getJSONArray("CauseList").getJSONObject(0).put("NewOfCause", "in a cause")
        all.put("MicroBlogPostList", array(json("DateTime" to NOW_TEXT, "Text" to "Endret", "NewOfUpdate" to "in an update")))
        val said = words().hazard(HazardText(all), all.getString("Area"))
        val more = said.more.map { it.value }
        for (value in listOf("on top", "in a cause", "in an update")) assertTrue("$value: $more", value in more)
        assertEquals("Endret", said.updates.single().text)
        // The head says its area, so "More details" does not repeat it, and says it where the head says another.
        assertNull(said.more.of("Area"))
        assertEquals(all.getString("Area"), words().hazard(HazardText(all), "Et annet sted").more.of("Area"))
    }

    @Test
    fun `MET's unknown fields and codes are listed as they came`() {
        val text = MetText(metText("certainty" to "Certain", "event" to "sandstorm", "level" to 7, "colour" to "purple"))
        val said = words().met(text)
        assertEquals("Certain", said.facts.of("certainty"))
        assertEquals("sandstorm", said.more.of("event"))
        assertEquals("7", said.more.of("level"))
        assertEquals("purple", said.more.of("colour"))
        assertEquals("a", said.more.of("id"))
        assertEquals("Between 200 and 600 m", said.facts.of("altitude"))
    }

    @Test
    fun `MET's heights say what they leave out, and a ceiling over every summit leaves out nothing`() {
        fun heights(
            altitude: Any?,
            ceiling: Any?,
        ) = words().met(MetText(metText("altitude" to altitude, "ceiling" to ceiling))).facts.of("altitude")

        assertEquals("Above 200 m", heights(200, 2743))
        assertEquals("Below 600 m", heights(null, 600))
        assertNull(heights(0, 2743))
    }

    @Test
    fun `a warning with no end says that none is given`() {
        val words = words()
        assertTrue(words.metTimes(NOW, null, null).contains(words.text(R.string.warnings_weather_no_end_long)))
        assertTrue(words.weatherPeriod(null, null, NOW).contains(words.text(R.string.warnings_weather_no_end)))
    }
}
