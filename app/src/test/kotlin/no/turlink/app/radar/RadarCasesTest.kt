package no.turlink.app.radar

import no.turlink.app.readSharedCases
import no.turlink.app.trips.Box
import no.turlink.app.trips.LonLatPoint
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

/**
 * The radar's pure rules against **the web's own cases** (`tests/unit/radar-cases.json`, copied by `scripts/sync-core-cases.sh`, D18):
 * how the answer is read, how new it is, where a place is in a picture and what a picture says of what the map shows (R54). A group
 * added to the file fails the last test until it is run here.
 */
class RadarCasesTest {
    private val file = readSharedCases("radar-cases.json")

    /** The bounds and size of the server's own pictures. */
    private val norway = RadarGrid(Box(4.1, 57.498099, 31.516582, 71.6), 1526, 1874)

    private val groups =
        mapOf<String, (JSONObject) -> Unit>(
            "parseList" to ::parseList,
            "stateOf" to { one ->
                val pictures = listOfNotNull(one.text("newest")?.let { RadarTime(millis(it), "made up") })
                val list = RadarList(state(one.getString("state")), pictures, Box(0.0, 0.0, 1.0, 1.0), 0, emptyList())
                assertEquals(one.name, state(one.getString("expect")), list.stateAt(millis(one.getString("now"))))
            },
            "at" to { one ->
                val expected = one.getJSONObject("expect")
                assertEquals(Pixel(expected.getInt("x"), expected.getInt("y")), norway.at(place(one.getJSONArray("place"))))
            },
            "part" to { one ->
                val got = norway.part(box(one.getJSONObject("box")), one.getDouble("more"))
                assertEquals(one.name, one.optJSONObject("expect")?.let(::part), got)
            },
            "corners" to { one ->
                val corners = one.getJSONArray("expect")
                val (west, north) = place(corners.getJSONArray(0))
                val (east, south) = place(corners.getJSONArray(2))
                same("corners", Box(west, south, east, north), norway.box(part(one.getJSONObject("part"))))
            },
            "leaves" to { one -> assertEquals("$one", one.getBoolean("expect"), norway.leaves(box(one.getJSONObject("box")))) },
            "withNear" to { one ->
                val got = withNear(box(one.getJSONObject("box")), place(one.getJSONArray("middle")))
                same(one.name, box(one.getJSONObject("expect")), got)
            },
            "outIn" to { one ->
                val out =
                    one.getJSONArray("out").objects().map { RadarOut(it.getString("name"), it.optJSONArray("at")?.let(::place)) }
                val expected = one.getJSONArray("expect").let { all -> (0 until all.length()).map { all.getString(it) } }
                assertEquals(one.name, expected, outIn(out, box(one.getJSONObject("box"))).map { it.name })
            },
            "read" to ::read,
        )

    private fun parseList(one: JSONObject) {
        val got = RadarList.of(one.optJSONObject("answer"))
        val expected = one.optJSONObject("expect") ?: return assertNull(one.name, got)
        assertNotNull(one.name, got)
        assertEquals(one.name, state(expected.getString("state")), got!!.state)
        assertEquals(one.name, millis(expected.getString("next")), got.next)
        val pictures = expected.getJSONArray("pictures").objects().map { RadarTime(millis(it.getString("time")), it.getString("url")) }
        assertEquals(one.name, pictures, got.pictures)
        val edges = expected.getJSONArray("bounds")
        assertEquals(one.name, Box(edges.getDouble(0), edges.getDouble(1), edges.getDouble(2), edges.getDouble(3)), got.bounds)
        val out = expected.getJSONArray("out").objects().map { RadarOut(it.getString("name"), it.optJSONArray("at")?.let(::place)) }
        assertEquals(one.name, out, got.out)
    }

    /** The picture of the case, packed as the server packs one and read as the app reads it. */
    private fun read(one: JSONObject) {
        val spots = one.getJSONArray("spots").objects().map { sky(it.getString("is")) to part(it) }
        val png =
            radarPng(160, 260, filter = { it % 5 }) { x, y ->
                spots.lastOrNull { (_, spot) -> spot.holds(Part(x, y, 1, 1)) }?.first ?: sky(one.getString("all"))
            }
        val middle = one.getJSONObject("middle").let { Pixel(it.getInt("x"), it.getInt("y")) }
        val view = one.optJSONObject("view")?.let(::part)
        val got = RadarPicture.of(png)!!.read(Part(100, 200, 40, 40), view, middle, one.getBoolean("leaves"))
        val expected = one.getJSONObject("expect")
        val seen =
            RadarSeen(
                wet = expected.getBoolean("wet"),
                near = expected.getBoolean("near"),
                blind = expected.getBoolean("blind"),
                middle = expected.getBoolean("middle"),
            )
        // What is known not to be seen is the app's own, and has its cases in RadarSaidTest.
        assertEquals(one.name, seen, got.copy(unseen = false))
    }

    @Test
    fun `R54 every shared case holds, and every group of them is run`() {
        val named =
            file
                .keys()
                .asSequence()
                .filter { file.opt(it) is JSONArray && it != "how" }
                .toSet()
        assertEquals(named, groups.keys)
        for ((group, run) in groups) {
            val cases = file.getJSONArray(group).objects()
            check(cases.isNotEmpty()) { "no $group cases" }
            cases.forEach(run)
        }
    }

    private fun same(
        name: String,
        expected: Box,
        got: Box,
    ) {
        assertEquals("$name, west", expected.west, got.west, 1e-6)
        assertEquals("$name, south", expected.south, got.south, 1e-6)
        assertEquals("$name, east", expected.east, got.east, 1e-6)
        assertEquals("$name, north", expected.north, got.north, 1e-6)
    }

    private val JSONObject.name get() = getString("name")

    private fun JSONObject.text(key: String) = opt(key) as? String

    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

    private fun millis(time: String) = Instant.parse(time).toEpochMilli()

    private fun state(wire: String) = RadarState.entries.first { it.wire == wire }

    private fun sky(name: String) = Sky.valueOf(name.uppercase())

    private fun place(at: JSONArray) = LonLatPoint(at.getDouble(0), at.getDouble(1))

    private fun part(of: JSONObject) = Part(of.getInt("x"), of.getInt("y"), of.getInt("width"), of.getInt("height"))

    private fun box(of: JSONObject) = Box(of.getDouble("west"), of.getDouble("south"), of.getDouble("east"), of.getDouble("north"))
}
