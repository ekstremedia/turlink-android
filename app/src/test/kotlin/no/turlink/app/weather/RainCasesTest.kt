package no.turlink.app.weather

import android.app.Application
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import no.turlink.app.SharedCases
import no.turlink.app.ui.map.WeatherWords
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.Locale

/**
 * The rules of the rain in the next two hours (R46) against the web's own cases, `tests/unit/weather-rain-cases.json`,
 * copied by `scripts/sync-core-cases.sh`: what is said, whether to wait, the bar, the answer as it is read, and the
 * sentences with the app's texts. A new case goes into the web's file, not here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RainCasesTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    private val shared = SharedCases("weather-rain-cases.json")

    private fun JSONObject.now() = Instant.parse(getString("now")).toEpochMilli()

    /** The case's answer, or null where there is none. */
    private fun JSONObject.rain(): Rain? = optJSONObject("rain")?.let { checkNotNull(parseRain(it)) { getString("name") } }

    private fun JSONObject.minutes(): Int? = if (isNull("minutes")) null else getInt("minutes")

    /** `expect` whole: a change or a state has its `minutes`, null or not, and nothing else has the key at all. */
    private fun JSONObject.outlook(): Outlook {
        val says = getString("says")
        val outlook =
            when (says) {
                "unseen" -> Outlook.Unseen
                "unavailable" -> Outlook.Unavailable
                "now" -> Outlook.Now
                "dry_then" -> Outlook.DryThen(minutes())
                "starts" -> Outlook.Starts(minutes())
                "stops" -> Outlook.Stops(minutes())
                "dry" -> Outlook.Dry(minutes())
                "wet" -> Outlook.Wet(minutes())
                else -> error("nothing says $says")
            }
        assertEquals("$says and its minutes", outlook is Outlook.Timed, has("minutes"))
        return outlook
    }

    @Test
    fun `R46 what the next two hours hold, as the web says it`() {
        for (case in shared.cases("outlook")) {
            val wanted = case.getJSONObject("expect").outlook()
            assertEquals(case.getString("name"), wanted, outlook(case.rain(), case.now()))
        }
    }

    @Test
    fun `R46 whether to wait before setting out, as the web says it`() {
        for (case in shared.cases("startWait")) {
            val wanted = case.optJSONObject("expect")?.let { StartWait(it.minutes()) }
            assertEquals(case.getString("name"), wanted, startWait(case.rain(), case.now()))
        }
    }

    @Test
    fun `R46 the bar, as the web draws it`() {
        for (case in shared.cases("bars")) {
            val name = case.getString("name")
            val drawn = rainBars(case.rain()!!, case.now())
            case.optJSONArray("levels")?.let { levels ->
                assertEquals(name, (0 until levels.length()).map(levels::getInt), drawn.map { it.level })
            }
            val single = case.optJSONArray("bars") ?: continue
            for (i in 0 until single.length()) {
                val expect = single.getJSONObject(i)
                val at = expect.getInt("at")
                val bar = drawn[if (at < 0) drawn.size + at else at]
                if (expect.has("from")) assertEquals("$name, from", expect.getDouble("from"), bar.from * 120, 1e-6)
                if (expect.has("to")) assertEquals("$name, to", expect.getDouble("to"), bar.to * 120, 1e-6)
                if (expect.has("level")) assertEquals("$name, level", expect.getInt("level"), bar.level)
            }
        }
    }

    @Test
    fun `R46 the answer is read as the contract has it`() {
        for (case in shared.cases("parseRain")) {
            // A body that is no object never gets this far: the wire hands on none.
            val rain = (case.opt("body") as? JSONObject)?.let(::parseRain)
            val name = case.getString("name")
            if (case.getString("expect") == "read") assertNotNull(name, rain) else assertNull(name, rain)
        }
    }

    @Test
    fun `R46 a broken entry among the rates is a hole, never dry`() {
        val rates = """[[0,0],[5,0],null,[],["15",0],[20],[25,"0"],[30,0],7]"""
        val rain =
            checkNotNull(
                parseRain(
                    JSONObject()
                        .put("radar", "ok")
                        .put("expires", "2026-03-10T14:00:00Z")
                        .put("from", "2026-03-10T12:00:00Z")
                        .put("rates", JSONArray(rates)),
                ),
            )
        val noon = Instant.parse("2026-03-10T12:00:00Z").toEpochMilli()

        assertEquals(
            listOf(RainRate(0.0, 0.0), RainRate(5.0, 0.0), RainRate(20.0, null), RainRate(25.0, null), RainRate(30.0, 0.0)),
            rain.rates,
        )
        // Dry only as far as the steps go without a hole, and the bar draws nothing over it.
        assertEquals(Outlook.Dry(5), outlook(rain, noon))
        assertEquals(3, rainBars(rain, noon).size)
    }

    private fun words(tag: String): WeatherWords {
        val there =
            app.createConfigurationContext(
                Configuration(app.resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) },
            )
        return WeatherWords(WeatherFormat(tag), english = tag == "en") { id, args -> there.resources.getString(id, *args) }
    }

    @Test
    fun `R46 the sentences of the panel and the chip, in the case's language`() {
        for (case in shared.cases("sentences")) {
            val words = words(case.getString("locale"))
            val name = case.getString("name")
            assertEquals(name, case.getString("panel"), words.panelSentence(case.rain(), case.now()))
            if (case.has("chip")) {
                val wanted = if (case.isNull("chip")) null else case.getString("chip")
                assertEquals(name, wanted, words.chipSentence(case.rain()!!, case.now()))
            }
        }
    }
}
