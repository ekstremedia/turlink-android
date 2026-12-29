package no.turlink.app.warnings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import no.turlink.app.readSharedCases
import no.turlink.app.routes.PreviewedLine
import no.turlink.app.trips.LonLatPoint
import no.turlink.app.ui.warnings.AlongRoute
import no.turlink.app.ui.warnings.Item
import no.turlink.app.ui.warnings.along
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate

/**
 * The warnings' pure rules against **the web's own cases** (`tests/unit/warnings-cases.json`, copied by
 * `scripts/sync-core-cases.sh`, D18): how the answers are read, the days and the run-out, what a place and a route's line
 * run into, and the words of MET's warnings (in Bokmål, as the cases are). Every group of the file is either run here or
 * named in [notHeld]; one added to it fails the last test until it is.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "nb")
class WarningsCasesTest {
    private val file = readSharedCases("warnings-cases.json")

    private val words by lazy {
        val context = ApplicationProvider.getApplicationContext<Context>()
        WarningWords("nb") { id, args -> context.getString(id, *args) }
    }

    /** Groups of the file that the app has no port of yet: none. */
    private val notHeld = emptySet<String>()

    private val groups =
        mapOf<String, (JSONObject) -> Unit>(
            "parseList" to ::parseList,
            "levelsOn" to { one ->
                val expected = one.objectOrNull("expect")?.let(::levels)
                assertEquals(one.name, expected, levelsOn(forecast(one.getJSONArray("days")), one.date("date"), one.now))
            },
            "dayDate" to { one -> assertEquals(one.name, one.date("expect"), dayDate(one.getInt("ahead"), one.now)) },
            "coversDay" to { one ->
                val warning = brief(one.getJSONObject("warning"))
                val got = one.dates().map { coversDay(warning, it, one.now) }
                assertEquals(one.name, one.list("expect"), got)
            },
            "endingOn" to { one ->
                val warning = brief(one.getJSONObject("warning"))
                val expected = one.list("expect").map { (it as? String)?.let(::millis) }
                assertEquals(one.name, expected, one.dates().map { endingOn(warning, it) })
            },
            "warningsOn" to { one ->
                val got = warningsOn(briefs(one.getJSONArray("warnings")), one.date("date"), one.now)
                assertEquals(one.name, one.list("expect").map { "$it" }, got.map { it.id })
            },
            "laterWarnings" to { one ->
                val got = laterWarnings(weathers(one.getJSONArray("warnings")), one.now)
                assertEquals(one.name, one.list("expect"), got.map { it.id })
            },
            "tellsNone" to { one ->
                val source = one.getJSONObject("source")
                val fetched = source.millisOrNull("fetched")
                val got = one.dates().map { tellsNone(state(source), fetched, it) }
                assertEquals(one.name, one.list("expect"), got)
            },
            "running" to { one ->
                val fetched = one.getJSONObject("list").millisOrNull("fetched")
                val got = running(weathers(one.getJSONArray("warnings")), fetched, one.getBoolean("doubtful"), one.now)
                assertEquals(one.name, weathers(one.getJSONArray("expect")), got)
            },
            "holds" to { one ->
                val list = WarningRead.list(one.getJSONObject("answer"))!!
                val got = holds(list, source(one.getString("source")), one.now, one.getBoolean("failed"))
                assertEquals(one.name, one.getBoolean("expect"), got)
            },
            "parseShapes" to ::parseShapes,
            "parseTexts" to ::parseTexts,
            "warningOn" to { one ->
                val texts = one.getJSONObject("texts")
                val held = Texts(state(texts), warnings = texts.getJSONArray("warnings").objects().map(::AvalancheText))
                val got = warningOn(held, one.getInt("region"), one.date("date"), one.now) != null
                assertEquals(one.name, one.getBoolean("expect"), got)
            },
            "varsomRegion" to { one ->
                val language = WarningLanguage.of(one.getString("language"))
                val got = varsomRegion(language, one.getString("region"), one.date("date"))
                assertEquals(one.name, one.getString("expect"), got)
            },
            "regionAt" to { one ->
                val (lon, lat) = point(one.getJSONArray("at"))
                val got = regionAt(WarningRead.regions(one.getJSONObject("shapes"))!!, lon, lat)?.number
                assertEquals(one.name, one.opt("expect").takeUnless { it == JSONObject.NULL }, got)
            },
            "counts" to { one ->
                val kind = source(one.getString("kind"))
                val got = one.list("levels").map { counts(kind, (it as Number).toInt()) }
                assertEquals(one.name, one.list("expect"), got)
            },
            "warnedAt" to ::warnedAt,
            "crosses" to { one ->
                val area = area(one.getJSONObject("area"))
                assertEquals(one.name, one.getBoolean("expect"), lines(one.getJSONArray("lines")).any(area::crossedBy))
            },
            "warnedAlong" to ::warnedAlong,
            "weatherTitle" to { one ->
                val warning = one.getJSONObject("warning")
                val got = words.weatherTitle(warning.opt("event") as? String, warning.getInt("level"))
                assertEquals(one.name, one.getString("expect"), got)
            },
            "eventName" to { one ->
                assertEquals(one.name, one.getString("expect"), words.eventName(one.getString("event")))
            },
            "weatherPeriod" to { one ->
                val warning = one.getJSONObject("warning")
                // A time as the cases have it written: see `how` in the file.
                val written = { at: Long, dated: Boolean ->
                    (if (dated) "d" else "") + Instant.ofEpochMilli(at).toString().substring(5, 16)
                }
                val got =
                    words.weatherPeriod(warning.millisOrNull("from"), warning.millisOrNull("to"), one.now, written)
                assertEquals(one.name, one.getString("expect"), got)
            },
            "weatherArea" to { one ->
                val warning = one.getJSONObject("warning")
                val expected =
                    one.objectOrNull("expect")?.let {
                        WarningPlace(it.getString("text"), WarningLanguage.of(it.getString("lang")))
                    }
                val got =
                    weatherArea(
                        warning.optString("area", ""),
                        warning.opt("area_en") as? String,
                        WarningLanguage.of(one.getString("language")),
                    )
                assertEquals(one.name, expected, got)
            },
        )

    @Test
    fun `R52 the shared cases`() {
        var cases = 0
        for ((name, check) in groups) {
            val group = file.getJSONArray(name).objects()
            group.forEach(check)
            cases += group.size
        }
        println("warnings-cases.json: $cases cases in ${groups.size} groups; not held: ${notHeld.joinToString()}")
    }

    @Test
    fun `every group of the file is run, or named as not held`() {
        val inFile = file.keys().asSequence().toSet() - setOf("about", "how")

        assertEquals(inFile, groups.keys + notHeld)
        assertEquals(emptySet<String>(), groups.keys.intersect(notHeld))
    }

    private fun parseList(one: JSONObject) {
        val list = WarningRead.list(one.opt("answer") as? JSONObject)
        val expected = one.objectOrNull("expect") ?: return assertNull(one.name, list)
        assertNotNull(one.name, list)
        for (name in expected.keys()) {
            val source = source(name)
            val want = expected.objectOrNull(name)?.let { listed(source, it) }
            assertEquals("${one.name}: $name", want, list!![source])
        }
    }

    private fun listed(
        source: Source,
        json: JSONObject,
    ): ListedSource {
        val fetched = json.millisOrNull("fetched")
        val shapes = json.opt("shapes") as? String
        return when (source) {
            Source.AVALANCHE -> AvalancheList(state(json), fetched, shapes, forecast(json.getJSONArray("days")))
            Source.WEATHER -> AreaList(state(json), fetched, shapes, weathers(json.getJSONArray("warnings")))
            else -> AreaList(state(json), fetched, shapes, areaWarnings(json.getJSONArray("warnings")))
        }
    }

    private fun parseShapes(one: JSONObject) {
        val answer = one.opt("answer") as? JSONObject
        val regions = WarningRead.regions(answer)
        if (one.getString("expect") == "refused") {
            assertNull(one.name, regions)
            assertNull(one.name, WarningRead.outlines(answer))
        } else {
            val ids = answer!!.getJSONArray("features").objects().map { it.getInt("id") }
            assertEquals(one.name, ids, regions!!.map { it.number })
        }
    }

    private fun parseTexts(one: JSONObject) {
        val texts = WarningRead.avalancheTexts(one.opt("answer") as? JSONObject, one.now)
        val expected = one.getJSONObject("expect")
        assertEquals(one.name, state(expected), texts.state)
        val warnings = expected.getJSONArray("warnings").objects()
        assertEquals(one.name, warnings.map(::plain), texts.warnings.map { plain(it.fields) })
    }

    private fun warnedAt(one: JSONObject) {
        val (lon, lat) = point(one.getJSONArray("at"))
        val got = warnedAt(shown(one.getJSONObject("shown"), one.now), lon, lat, one.now)
        val expected = one.getJSONObject("expect")
        for (name in expected.keys()) {
            val want =
                (expected.opt(name) as? JSONArray)?.objects()?.map {
                    Warned(
                        source(it.getString("kind")),
                        it.getInt("level"),
                        "${it.get("id")}",
                        it.getString("name"),
                        it.getBoolean("everywhere"),
                    )
                }
            assertEquals("${one.name}: $name", want, got[source(name)])
        }
    }

    private fun warnedAlong(one: JSONObject) {
        val shown = shown(one.getJSONObject("shown"), one.now)
        val got = runBlocking { warnedAlong(shown, lines(one.getJSONArray("lines")), one.now, Dispatchers.Unconfined) }
        val expected = one.getJSONObject("expect")
        for (name in expected.keys()) {
            val source = expected.getJSONObject(name)
            val found =
                source.getJSONArray("found").objects().map { crossing ->
                    Crossing(
                        source(crossing.getString("kind")),
                        "${crossing.get("id")}",
                        crossing.getInt("level"),
                        crossing.getString("name"),
                        crossing.getBoolean("everywhere"),
                        crossing.getJSONArray("days").objects().map {
                            CrossingDay(it.date("date"), (it.opt("level") as? Number)?.toInt())
                        },
                    )
                }
            val untold = source.getJSONArray("untold").values().map { LocalDate.parse(it as String) }
            assertEquals("${one.name}: $name", SourceAlong(found, untold), got[source(name)])
        }
        saidOfWholeLine(one.name, shown, got)
    }

    /**
     * The words of what a case's line runs into, as of a route's whole line: a row for each warning found, and "there is no
     * warning" only with nothing found and every source current, not on its way and told of all three days.
     */
    private fun saidOfWholeLine(
        name: String,
        shown: ShownWarnings,
        told: WarnedAlong,
    ) {
        val of = PreviewedLine.Of("a", null, "1", whole = true)
        val said = words.along(AlongRoute(of, shown, told, shown.at))
        val present = Source.entries.filter { it != Source.WEATHER || shown.weather != null }
        val found = present.flatMap { told[it].found }
        assertEquals(name, found.map { Item(it.kind, it.id) }.toSet(), said.rows.map { it.item }.toSet())
        assertEquals("$name: the highest level first", said.rows.map { it.level }.sortedDescending(), said.rows.map { it.level })

        fun state(source: Source) =
            when (source) {
                Source.AVALANCHE -> shown.avalanche.state to shown.avalanche.pending
                Source.FLOOD -> shown.flood.state to shown.flood.pending
                Source.LANDSLIDE -> shown.landslide.state to shown.landslide.pending
                Source.WEATHER -> shown.weather!!.let { it.state to it.pending }
            }
        val all = present.all { told[it].untold.isEmpty() && state(it) == SourceState.OK to false }
        val none = said.none != null
        assertTrue("$name: none among the notes", said.notes.none { it.text.startsWith("Det er ikke noe varsel") })
        assertEquals("$name: ${said.notes}", all && found.isEmpty(), none)
        // A source the list does not name is spoken of nowhere.
        if (shown.weather == null) {
            val spoken = listOfNotNull(said.none) + said.notes.map { it.text } + said.credits.map { it.name }
            assertEquals(name, emptyList<String>(), spoken.filter { "vær" in it.lowercase() || "MET" in it })
        }
    }

    /** What the client holds of each source, as the web's `Shown`. */
    private fun shown(
        json: JSONObject,
        now: Long,
    ): ShownWarnings {
        val avalanche = json.getJSONObject("avalanche")
        return ShownWarnings(
            WarningsSite.ON,
            ShownAvalanche(
                state(avalanche),
                avalanche.millisOrNull("fetched"),
                forecast(avalanche.getJSONArray("days")),
                avalanche.objectOrNull("shapes")?.let { WarningRead.regions(it) },
                avalanche.getBoolean("areas"),
                avalanche.getBoolean("pending"),
            ),
            areas(json.getJSONObject("flood"), ::areaWarnings),
            areas(json.getJSONObject("landslide"), ::areaWarnings),
            json.objectOrNull("weather")?.let { areas(it, ::weathers) },
            now,
        )
    }

    private fun <W : BriefWarning> areas(
        json: JSONObject,
        read: (JSONArray) -> List<W>,
    ) = ShownAreas(
        state(json),
        json.millisOrNull("fetched"),
        read(json.getJSONArray("warnings")),
        outlines = json.objectOrNull("shapes")?.let { WarningRead.outlines(it) },
        areas = json.getBoolean("areas"),
        pending = json.getBoolean("pending"),
    )

    private fun forecast(days: JSONArray) =
        days.objects().map {
            ForecastDay(it.date("date"), millis(it.getString("to")), levels(it.getJSONObject("levels")), it.millisOrNull("from"))
        }

    private fun levels(json: JSONObject) = json.keys().asSequence().associate { it.toInt() to json.getInt(it) }

    /** A warning of a case, which may name only what the rule it is for reads. */
    private fun brief(json: JSONObject): BriefWarning = if (json.opt("id") is Number) areaWarnings(json) else weather(json)

    private fun briefs(rows: JSONArray) = rows.objects().map(::brief)

    private fun areaWarnings(json: JSONObject) =
        AreaWarning(
            "${json.get("id")}",
            json.getInt("level"),
            millis(json.getString("from")),
            millis(json.getString("to")),
            json.getString("area"),
        )

    private fun areaWarnings(rows: JSONArray) = rows.objects().map { areaWarnings(it) }

    private fun weather(json: JSONObject) =
        WeatherWarning(
            id = json.optString("id", ""),
            event = json.optString("event", ""),
            level = json.optInt("level", 0),
            from = json.millisOrNull("from"),
            to = json.millisOrNull("to"),
            area = json.optString("area", ""),
            areaEn = json.opt("area_en") as? String,
            lapses = (json.opt("lapses") as? String)?.let(LocalDate::parse),
        )

    private fun weathers(rows: JSONArray) = rows.objects().map(::weather)

    private fun area(geometry: JSONObject): Area = WarningRead.outlines(collection(feature(1, geometry)))!!.getValue("1")

    private fun lines(rows: JSONArray) =
        rows.values().map { line ->
            WarnedLine((line as JSONArray).values().map { point(it as JSONArray).let { (lon, lat) -> LonLatPoint(lon, lat) } })
        }

    private fun point(json: JSONArray) = json.getDouble(0) to json.getDouble(1)

    private fun source(wire: String) = Source.entries.first { it.wire == wire }

    private fun state(json: JSONObject) = SourceState.entries.first { it.name.lowercase() == json.getString("state") }

    private fun millis(time: String) = Instant.parse(time).toEpochMilli()

    private val JSONObject.name get() = getString("name")

    private val JSONObject.now get() = millis(getString("now"))

    private fun JSONObject.millisOrNull(key: String) = (opt(key) as? String)?.let(::millis)

    private fun JSONObject.objectOrNull(key: String) = opt(key) as? JSONObject

    private fun JSONObject.date(key: String) = LocalDate.parse(getString(key))

    private fun JSONObject.dates() = getJSONArray("dates").values().map { LocalDate.parse(it as String) }

    private fun JSONObject.list(key: String) = getJSONArray(key).values()

    private fun JSONArray.values(): List<Any> = (0 until length()).map { get(it) }

    private fun JSONArray.objects() = values().map { it as JSONObject }

    /** JSON as maps and lists, which can be compared. */
    private fun plain(value: Any): Any =
        when (value) {
            is JSONObject -> value.keys().asSequence().associateWith { plain(value.get(it)) }
            is JSONArray -> value.values().map(::plain)
            else -> value
        }
}
