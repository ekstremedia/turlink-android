package no.turlink.app.warnings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The server's answers as they are read (`docs/app-api.md`, "Warnings"; map-screen R52). */
class WarningReadTest {
    private val unavailable = AreaList<AreaWarning>(SourceState.UNAVAILABLE)

    @Test
    fun `R52 each day has its own levels, and a day that is missing is unknown`() {
        val days = WarningRead.list(answerList())!!.avalanche.days

        assertEquals(mapOf(3003 to 3, 3028 to 2), levelsOn(days, TODAY, NOW))
        assertEquals(mapOf(3003 to 2), levelsOn(days, TOMORROW, NOW))
        assertNull(levelsOn(days, AFTER, NOW))
    }

    @Test
    fun `R52 a source that says nothing readable is not available, and no readable source is no list`() {
        val only = WarningRead.list(json("sources" to json("avalanche" to json("state" to "unavailable"))))!!

        assertEquals(AvalancheList(SourceState.UNAVAILABLE), only.avalanche)
        assertEquals(unavailable, only.flood)
        assertEquals(unavailable, only.landslide)
        assertNull(only.weather)
        assertNull(WarningRead.list(null))
        assertNull(WarningRead.list(json()))
        assertNull(WarningRead.list(json("sources" to json())))
        assertNull(WarningRead.list(json("sources" to json("avalanche" to json("state" to "ok")))))
        assertNull(WarningRead.list(json("sources" to json("avalanche" to json("state" to "soon")))))
    }

    @Test
    fun `R52 each source is read by itself, and never one warning fewer than were sent`() {
        val answer = answerList("aaa", listOf(areaJson(1, 3)), listOf(areaJson(2)))
        val list = WarningRead.list(answer)!!
        assertEquals(AreaList(SourceState.OK, NOW, "f10d", listOf(flood(1, 3))), list.flood)

        val wrongs =
            listOf("level" to 1, "level" to 5, "level" to "2", "id" to "x", "id" to 1.5, "to" to "soon", "from" to null)
        for ((key, value) in wrongs) {
            val broken = areaJson(3).put(key, value ?: org.json.JSONObject.NULL)
            val read = WarningRead.list(answerList("aaa", listOf(areaJson(1), broken), listOf(areaJson(2))))!!
            assertEquals("$key $value", unavailable, read.flood)
            assertEquals(1, read.landslide.warnings.size)
            assertEquals(2, read.avalanche.days.size)
        }
        // A hazard's `ok` with no list is not "no warnings".
        answer.remove("flood")
        assertEquals(SourceState.UNAVAILABLE, WarningRead.list(answer)!!.flood.state)
    }

    @Test
    fun `R52 a level nobody knows leaves its region unknown, and a day that cannot be read takes the source`() {
        val answer = answerList()
        answer.put("avalanche", array(dayJson("2026-12-24", "2026-12-23", "3001" to 9, "3003" to "3", "3028" to 0, "x" to 1)))
        assertEquals(
            mapOf(3028 to 0),
            WarningRead
                .list(answer)!!
                .avalanche.days
                .single()
                .levels,
        )

        answer.put("avalanche", array(json("date" to "2026-12-24")))
        val read = WarningRead.list(answer)!!
        assertEquals(SourceState.UNAVAILABLE, read.avalanche.state)
        assertEquals(SourceState.OK, read.flood.state)
    }

    @Test
    fun `a time with an offset is read, and a hash that is no hash is none`() {
        val answer = answerList("../x")
        answer.getJSONObject("sources").getJSONObject("avalanche").put("fetched", "2026-12-24T13:00:00+01:00")

        val avalanche = WarningRead.list(answer)!!.avalanche
        assertEquals(NOW, avalanche.fetched)
        assertNull(avalanche.shapes)
    }

    @Test
    fun `R52 every event and colour of MET's is kept, known here or not`() {
        val list =
            WarningRead
                .list(
                    withMet(
                        listOf(
                            metJson("a", "event" to "volcanicAsh", "level" to 9),
                            json("id" to "b", "level" to 0),
                            metJson("c", "level" to 4),
                        ),
                    ),
                )!!
                .weather!!

        assertEquals(SourceState.OK, list.state)
        assertEquals(listOf("a" to 0, "b" to 0, "c" to 4), list.warnings.map { it.id to it.level })
        assertEquals(listOf("volcanicAsh", "", "forestFire"), list.warnings.map { it.event })
        assertNull(list.warnings[1].areaEn)
        assertNull(list.warnings[1].to)
    }

    @Test
    fun `R52 one of MET's that cannot be read leaves its list not available, never empty, and NVE's as they are`() {
        for ((key, value) in listOf("id" to 7, "id" to "", "to" to "soon", "from" to "then")) {
            val list = WarningRead.list(withMet(listOf(metJson("a"), metJson("b").put(key, value))))!!
            assertEquals("$key $value", AreaList<WeatherWarning>(SourceState.UNAVAILABLE), list.weather)
            assertEquals(2, list.avalanche.days.size)
        }
        val down = WarningRead.list(withMet(emptyList(), json("state" to "unavailable")))!!
        assertEquals(SourceState.UNAVAILABLE, down.weather!!.state)
    }

    @Test
    fun `R52 MET is nothing where the answer does not name it, and a source nobody knows is passed over`() {
        val answer = answerList()
        answer.getJSONObject("sources").put("volcano", json("state" to "ok"))

        assertNull(WarningRead.list(answer)!!.weather)
    }

    @Test
    fun `R52 regions that cannot all be read are none, and an outline that cannot be is left out whole`() {
        assertEquals(listOf(3003, 3028), regions().map { it.number })
        assertEquals("Jotunheimen", regions()[1].name)
        assertNull(WarningRead.regions(null))
        assertNull(WarningRead.regions(json()))
        assertNull(WarningRead.regions(collection()))

        val good = array(ringJson(10.0, 60.0))
        val broken =
            listOf(
                json("type" to "Point", "coordinates" to array(10.0, 60.0)),
                multiPolygon(),
                multiPolygon(array()),
                multiPolygon(good, array(lineJson(10.0 to 60.0, 11.0 to 60.0))),
                multiPolygon(good, array(array(array(10.0, 60.0), array("x", 61.0), array(11.0, 61.0)))),
            )
        for (geometry in broken) {
            val features = collection(feature(1, geometry, "A"), feature(2, multiPolygon(good), "B"))
            assertNull("$geometry", WarningRead.regions(features))
            assertEquals("$geometry", setOf("2"), WarningRead.outlines(features)!!.keys)
        }
    }

    @Test
    fun `R52 two outlines of one warning are one area with both, and no part is dropped`() {
        val both =
            WarningRead
                .outlines(outlinesJson(1 to (10.0 to 60.0), 1 to (20.0 to 60.0), 2 to (30.0 to 60.0)))!!
        assertTrue(both.getValue("1").contains(10.5, 60.5))
        assertTrue(both.getValue("1").contains(20.5, 60.5))
        assertEquals(setOf("1", "2"), both.keys)

        // One of the two that cannot be read: the warning then counts everywhere, not only where the other is.
        val unread = feature(1, json("type" to "Point"))
        val half = feature(1, multiPolygon(array(ringJson(10.0, 60.0))))
        val other = feature(2, multiPolygon(array(ringJson(30.0, 60.0))))
        for (features in listOf(collection(half, unread, other), collection(unread, half, other))) {
            assertEquals(setOf("2"), WarningRead.outlines(features)!!.keys)
        }
    }

    @Test
    fun `R52 a whole warning keeps every field, and one that has run out is dropped`() {
        val warning =
            json(
                "RegionId" to 3003,
                "RegionName" to "Nordenskiöld Land",
                "DangerLevel" to "3",
                "ValidFrom" to "2026-12-23T23:00:00.000Z",
                "ValidTo" to "2026-12-24T22:59:59.000Z",
                "AFieldNobodyHereKnows" to json("deep" to array(1, 2)),
            )
        val answer = json("state" to "ok", "fetched" to NOW_TEXT, "warnings" to array(warning))

        val texts = WarningRead.avalancheTexts(answer, NOW)
        assertEquals(NOW, texts.fetched)
        val text = texts.warnings.single()
        assertEquals(3, text.dangerLevel)
        assertEquals(warning.length(), text.fields.length())
        assertEquals(
            "[1,2]",
            text.fields
                .getJSONObject("AFieldNobodyHereKnows")
                .getJSONArray("deep")
                .toString(),
        )
        assertNotNull(warningOn(texts, 3003, TODAY, NOW))
        assertNull(warningOn(texts, 3003, TOMORROW, NOW))
        assertNull(warningOn(texts, 3028, TODAY, NOW))
        // Read while it held, shown after: it is gone.
        assertNull(warningOn(texts, 3003, TODAY, at("2026-12-24T23:00:00Z")))
        // All run out: there is nothing to show, which is not the same as no danger.
        val none = Texts.unavailable<AvalancheText>()
        assertEquals(none, WarningRead.avalancheTexts(answer, at("2026-12-26T00:00:00Z")))
        assertEquals(none, WarningRead.avalancheTexts(json("state" to "unavailable"), NOW))
        assertEquals(none, WarningRead.avalancheTexts(null, NOW))
    }

    @Test
    fun `R52 a hazard's text goes by its number, and one of MET's with no end holds`() {
        val hazard =
            WarningRead.hazardTexts(
                json(
                    "state" to "old",
                    "warnings" to array(json("Id" to "525535", "ActivityLevel" to "3", "ValidTo" to "2026-12-25T05:59:00.000Z")),
                ),
                NOW,
            )
        assertEquals(SourceState.OLD, hazard.state)
        assertEquals("525535", hazard.warnings.single().id)
        assertEquals(3, hazard.warnings.single().level)

        val met =
            WarningRead.metTexts(
                json("state" to "ok", "warnings" to array(json("id" to "a", "level" to 9, "description" to "Stor fare."))),
                at("2030-01-01T00:00:00Z"),
            )
        assertEquals(0, met.warnings.single().level)
        assertNull(met.warnings.single().to)
        val ended = json("state" to "ok", "warnings" to array(json("id" to "a", "to" to "soon")))
        assertTrue(WarningRead.metTexts(ended, NOW).warnings.isEmpty())
        assertFalse(WarningRead.metTexts(ended, NOW).state == SourceState.OK)
    }
}
