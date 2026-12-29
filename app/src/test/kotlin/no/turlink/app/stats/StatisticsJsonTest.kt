package no.turlink.app.stats

import org.json.JSONException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** GET stats and GET stats/months/{month}, with synthetic recordings on either side of New Year. */
class StatisticsJsonTest {
    private val uuid = "00000000-0000-4000-8000-000000000001"
    private val clock = List(24) { if (it == 0) 120 else 0 }.joinToString(",")
    private val overview =
        """
        {
          "days":[["2025-12-31",[80,65,41,1,3],1,[1,1,1]],["2026-01-01",[120,90,null,0,4],0,[1,0,1]]],
          "months":{"2025-12":[${List(23) { 0 }.joinToString(",")},80],"2026-01":[$clock]},
          "coverage":{"all":[1,1,1],"2025":[1,1,1],"2025-12":[1,1,1],"2026":[1,0,1],"2026-01":[1,0,1]},
          "records":{"distance":[200,"$uuid"],"height":[-5,"$uuid"],"climb":[1,"2025-12-31"],
            "steps":[41,"2025-12-31"],"streak":[1,"2025-12-29","2026-01-04"]},
          "unfinished":{"count":2,"uuid":"$uuid","distance_m":85,"last_fix_ms":1767225600000}
        }
        """.trimIndent()
    private val detail =
        """
        {"month":"2026-01","days":{"2026-01-01":{
          "hours":[[0,[120,90,null,0,4]],[22,[240,173,520,null,9]]],
          "walks":[{"uuid":"$uuid","name":null,"distance_m":120,"whole_m":411,"began_earlier":true}]
        }}}
        """.trimIndent()

    @Test
    fun `a New Year crossing counts once for starts and distinct coverage`() {
        val result = parseOverview(JSONObject(overview))
        assertEquals(1, result.days.sumOf { it.starts })
        assertEquals(Values(200, 155, 41, 1, 7), totals(result.days))
        assertEquals(Coverage(1, 1, 1), result.coverage["all"])
        assertEquals(Coverage(1, 0, 1), result.coverage["2026-01"])
        assertEquals(120L, result.months.getValue("2026-01").first())
        assertEquals(80L, result.months.getValue("2025-12").last())
        assertEquals(Best(200, uuid), result.records.distance)
        assertEquals(Best(-5, uuid), result.records.height)
        assertEquals(Best(1, "2025-12-31"), result.records.climb)
        assertEquals(Best(41, "2025-12-31"), result.records.steps)
        assertEquals(Streak(1, "2025-12-29", "2026-01-04"), result.records.streak)
        assertEquals(Unfinished(uuid, 85, 1767225600000L, 2), result.unfinished)
    }

    @Test
    fun `empty history and empty month are successful replies`() {
        val json =
            JSONObject(
                """{"days":[],"months":{},"coverage":{},"unfinished":null,"records":{
                   "distance":null,"height":null,"climb":null,"steps":null,"streak":null}}""",
            )
        val result = parseOverview(json)
        assertEquals(emptyList<Day>(), result.days)
        assertNull(result.unfinished)
        assertEquals(Records(null, null, null, null, null), result.records)
        assertEquals(Detail("2026-01", emptyMap()), parseDetail(JSONObject("""{"month":"2026-01","days":{}}"""), "2026-01"))
    }

    @Test
    fun `four values without weight and sparse local hours both keep unmeasured readings`() {
        val day = parseDetail(JSONObject(detail), "2026-01").days.getValue("2026-01-01")
        assertEquals(Values(120, 90, null, 0, 4), day.hours[0])
        assertEquals(Values(240, 173, 520, null, 9), day.hours[22])
        assertEquals(Walk(uuid, null, 120, 411, true), day.walks.single())
        val noWeight = detail.replace(",0,4]", ",0]").replace(",null,9]", ",null]")
        val hours = parseDetail(JSONObject(noWeight), "2026-01").days.getValue("2026-01-01").hours
        assertEquals(Values(120, 90, null, 0), hours[0])
        assertNull(hours[22]?.calories)
    }

    @Test
    fun `reject malformed or unordered days before a partial answer can replace an offline copy`() {
        for (broken in listOf(
            overview.replace("2026-01-01", "2025-12-31"),
            overview.replace("2026-01-01", "2025-11-01"),
            overview.replace("2026-01-01", "2026-02-30"),
            overview.replace("120,90,", "120,-90,"),
            overview.replace("120,90,", "120,90.5,"),
            overview.replace("120,90,", """120,"90","""),
            overview.replace("120,90,null,0,4", "120,90,null,0,null"),
            overview.replace("120,90,null,0,4", "120,90,null"),
            overview.replace("[1,0,1]", "[1,2,1]"),
            overview.replace("[$clock]", "[120]"),
            overview.replace(uuid, "../trips"),
            overview.replace("\"count\":2", "\"count\":0"),
            overview.replace("\"count\":2", "\"count\":4294967296"),
        )) {
            assertThrows(JSONException::class.java) { parseOverview(JSONObject(broken)) }
        }
    }

    @Test
    fun `reject a month mismatch and malformed hours or walks`() {
        assertThrows(JSONException::class.java) { parseDetail(JSONObject(detail), "2026-02") }
        for (broken in listOf(
            detail.replace("2026-01-01", "2026-01-32"),
            detail.replace("2026-01-01", "2026-02-01"),
            detail.replace("[22,", "[24,"),
            detail.replace("[22,", "[0,"),
            detail.replace("[0,", "[23,"),
            detail.replace("true", "\"true\""),
            detail.replace("\"name\":null", "\"name\":3"),
            detail.replace(uuid, "../trips"),
        )) {
            assertThrows(JSONException::class.java) { parseDetail(JSONObject(broken), "2026-01") }
        }
    }
}
