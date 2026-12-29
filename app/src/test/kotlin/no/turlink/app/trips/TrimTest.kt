package no.turlink.app.trips

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The core's own cases of trimming (`trim.json`, copied by `scripts/sync-core-cases.sh`), every one of them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TrimTest {
    private val cases: List<JSONObject> =
        checkNotNull(javaClass.classLoader?.getResourceAsStream("trim.json")).bufferedReader().readText().let {
            val all = JSONObject(it).getJSONArray("trim")
            List(all.length(), all::getJSONObject)
        }

    private fun JSONArray.number(at: Int): Double? = if (isNull(at)) null else getDouble(at)

    private fun JSONObject.number(key: String): Double? = if (isNull(key)) null else getDouble(key)

    private fun track(case: JSONObject): TrimTrack {
        val points = case.getJSONArray("points")
        return TrimTrack(
            List(points.length()) {
                val p = points.getJSONArray(it)
                TrimFix(p.number(0)!!, p.number(1)!!, p.number(2), if (p.isNull(3)) null else p.getLong(3), p.number(4), p.getInt(5) == 1)
            },
        )
    }

    private fun same(
        what: String,
        expected: JSONObject,
        found: TrimNumbers,
    ) {
        assertEquals("$what: metres", expected.getDouble("distance_m"), found.distanceM, 0.1)
        listOf(
            Triple("seconds", expected.number("duration_s"), found.durationS),
            Triple("ascent", expected.number("ascent_m"), found.ascentM),
        ).forEach { (name, wanted, got) ->
            if (wanted == null || got == null) assertEquals("$what: $name", wanted, got) else assertEquals("$what: $name", wanted, got, 0.1)
        }
    }

    @Test
    fun `every case is cut where the core cuts it`() {
        assertTrue(cases.size > 10)
        for (case in cases) {
            val expected = case.getJSONObject("suggest")
            val reason = if (expected.isNull("to_reason")) null else TrimReason.valueOf(expected.getString("to_reason").uppercase())
            val wanted = TrimCuts(expected.number("from")?.toInt(), expected.number("to")?.toInt(), reason)
            assertEquals(case.getString("name"), wanted, track(case).suggest())
        }
    }

    @Test
    fun `every case is measured as the core measures it`() {
        for (case in cases) {
            val track = track(case)
            val measures = case.getJSONArray("measure")
            for (i in 0 until measures.length()) {
                val expected = measures.getJSONObject(i)
                val found = track.measure(expected.getInt("from"), expected.getInt("to"))!!
                val name = case.getString("name")
                same("$name, kept", expected.getJSONObject("kept"), found.kept)
                same("$name, start", expected.getJSONObject("lost_start"), found.lostStart)
                same("$name, end", expected.getJSONObject("lost_end"), found.lostEnd)
            }
        }
    }

    @Test
    fun `no track and a pair that is none have no answer`() {
        val none = TrimTrack(emptyList())
        assertEquals(TrimCuts(), none.suggest())
        assertNull(none.measure(0, 0))
        val two = TrimTrack(listOf(TrimFix(60.0, 10.0), TrimFix(60.1, 10.0)))
        assertNull(two.measure(1, 0))
        assertNull(two.measure(0, 2))
        assertNull(two.measure(-1, 1))
    }
}
