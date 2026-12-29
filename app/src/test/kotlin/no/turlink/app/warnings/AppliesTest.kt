package no.turlink.app.warnings

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What applies where (map-screen R52): at a place today, and along a route on the three days. */
class AppliesTest {
    private fun at(
        shown: ShownWarnings,
        lon: Double = 10.5,
        lat: Double = 60.5,
        now: Long = NOW,
    ) = warnedAt(shown, lon, lat, now)

    private fun along(
        shown: ShownWarnings,
        vararg lines: WarnedLine = arrayOf(warnedLine(9.5 to 60.5, 13.5 to 60.5)),
    ) = runBlocking { warnedAlong(shown, lines.toList(), NOW, Dispatchers.Unconfined) }

    private val threeDays = listOf(TODAY, TOMORROW, AFTER)

    @Test
    fun `R52 the sign counts avalanche from level 3, and every other kind from its first`() {
        assertEquals(listOf(false, false, true, true, true), (1..5).map { counts(Source.AVALANCHE, it) })
        for (kind in listOf(Source.FLOOD, Source.LANDSLIDE)) {
            assertEquals(listOf(false, true), listOf(counts(kind, 0), counts(kind, 1)))
        }
        // MET's colour may be one nobody here knows (level 0): a warning all the same.
        assertEquals(listOf(true, true), listOf(counts(Source.WEATHER, 0), counts(Source.WEATHER, 2)))
    }

    @Test
    fun `R52 every avalanche level from 1 is listed at the place, and 0 is not assessed`() {
        assertEquals(
            listOf(Warned(Source.AVALANCHE, 3, "3003", "Nordenskiöld Land", everywhere = false)),
            at(shownAll()).avalanche,
        )

        fun levelled(level: Int) =
            at(shownAll(shownAvalanche().copy(days = listOf(days()[0].copy(levels = mapOf(3028 to level))))), 12.5)
                .avalanche
                ?.map { it.level }
        assertEquals(listOf(listOf(1), listOf(2), listOf(3)), (1..3).map(::levelled))
        assertEquals(emptyList<Int>(), levelled(0))
        // A place in no region.
        assertEquals(emptyList<Warned>(), at(shownAll(), 8.0, 59.0).avalanche)
    }

    @Test
    fun `R52 the day is Norway's, and one that has run out is never read`() {
        // 00:30 on the 25th in Norway: level 2 that day, where the 24th had a 3.
        assertEquals(
            2,
            at(
                shownAll(),
                now =
                    no.turlink.app.warnings
                        .at("2026-12-24T23:30:00Z"),
            ).avalanche!!.single().level,
        )
        // No forecast for the 26th.
        assertNull(
            at(
                shownAll(),
                now =
                    no.turlink.app.warnings
                        .at("2026-12-25T23:30:00Z"),
            ).avalanche,
        )
    }

    @Test
    fun `R52 what cannot be told is null, never nothing`() {
        val told = shownAvalanche()
        assertNull(at(shownAll(told.copy(state = SourceState.UNAVAILABLE))).avalanche)
        assertNull(at(shownAll(told.copy(regions = null))).avalanche)
        assertNull(at(shownAll(told.copy(days = emptyList()))).avalanche)
        // The 25th says nothing of the region at 12 to 13 east.
        assertNull(
            at(
                shownAll(),
                12.5,
                now =
                    no.turlink.app.warnings
                        .at("2026-12-25T10:00:00Z"),
            ).avalanche,
        )
        // An old list still holds until its days run out.
        assertEquals(1, at(shownAll(told.copy(state = SourceState.OLD))).avalanche!!.size)
    }

    @Test
    fun `R52 a source that cannot tell of today never says that nothing is warned at a place`() {
        val quiet = shownAreas<AreaWarning>()
        for (silent in listOf(quiet.copy(fetched = null), quiet.copy(state = SourceState.OLD, fetched = null))) {
            val got = at(shownAll(flood = silent, landslide = silent))
            assertNull("$silent", got.flood)
            assertNull("$silent", got.landslide)
        }
        val weather = shownAreas<WeatherWarning>().copy(fetched = null)
        assertNull(at(shownAll(weather = weather)).weather)

        // An old list that says from when it is, with warnings elsewhere: its age is said, not that it is not available.
        val elsewhere = shownAreas(listOf(flood(1, 3)), mapOf("1" to square(20.0, 60.0))).copy(state = SourceState.OLD)
        assertEquals(emptyList<Warned>(), at(shownAll(flood = elsewhere)).flood)

        // What it does warn of is still said.
        val found = shownAreas(listOf(flood(1, 3))).copy(fetched = null)
        assertEquals(listOf("1"), at(shownAll(flood = found)).flood!!.map { it.id })
    }

    @Test
    fun `R52 a flood warning is at its area, and one with no area is everywhere`() {
        val all =
            shownAll(
                flood = shownAreas(listOf(flood(1, 3)), mapOf("1" to square(10.0, 60.0))),
                landslide = shownAreas(listOf(flood(2))).copy(areas = false),
            )
        assertEquals(listOf(Warned(Source.FLOOD, 3, "1", "Deler av Østlandet", everywhere = false)), at(all).flood)
        assertEquals(emptyList<Warned>(), at(all, 8.0, 59.0).flood)
        // The map service is down: the warning must not disappear.
        for (lon in listOf(10.5, 8.0)) assertEquals(listOf(true), at(all, lon).landslide!!.map { it.everywhere })
        // Run out, it is gone, with or without an area.
        val later =
            at(
                all,
                now =
                    no.turlink.app.warnings
                        .at("2026-12-25T06:00:00Z"),
            )
        assertEquals(emptyList<Warned>(), later.flood)
        assertEquals(emptyList<Warned>(), later.landslide)
    }

    @Test
    fun `R52 while areas are on their way the others are kept, and where none is it cannot be told`() {
        val flood =
            shownAreas(listOf(flood(1, 3), flood(3, 4)), mapOf("1" to square(10.0, 60.0)))
                .copy(areas = false, pending = true)

        assertEquals(listOf("1"), at(shownAll(flood = flood)).flood!!.map { it.id })
        assertNull(at(shownAll(flood = flood), 8.0, 59.0).flood)
    }

    @Test
    fun `R52 a source that cannot be told says nothing of the others, and MET's is empty where it is no part`() {
        val all =
            shownAll(
                flood = ShownAreas(SourceState.UNAVAILABLE),
                landslide = shownAreas(listOf(flood(2))).copy(areas = false, pending = true),
            )
        val told = at(all)
        assertEquals(1, told.avalanche!!.size)
        assertNull(told.flood)
        assertNull(told.landslide)
        assertEquals(emptyList<Warned>(), told.weather)
        assertNull(at(shownAll(weather = ShownAreas(SourceState.UNAVAILABLE))).weather)
    }

    @Test
    fun `R52 MET's is at its area, and everywhere when it has none`() {
        val weather = shownAreas(listOf(met("a"), met("b", 3)), mapOf("a" to square(10.0, 60.0)))
        val all = shownAll(weather = weather)

        assertEquals(listOf("b" to true, "a" to false), at(all).weather!!.map { it.id to it.everywhere })
        assertEquals(listOf("b"), at(all, 8.0, 59.0).weather!!.map { it.id })
    }

    @Test
    fun `R52 a route lists each region it crosses from level 1, with the level of each day`() {
        val three =
            threeDays.mapIndexed { at, date ->
                ForecastDay(
                    date,
                    no.turlink.app.warnings
                        .at("${date}T22:59:59Z"),
                    mapOf(3003 to listOf(1, 2, 0)[at], 3028 to 0),
                )
            }

        val told = along(shownAll(shownAvalanche().copy(days = three))).avalanche

        val days = listOf(CrossingDay(TODAY, 1), CrossingDay(TOMORROW, 2), CrossingDay(AFTER, 0))
        assertEquals(
            SourceAlong(listOf(Crossing(Source.AVALANCHE, "3003", 2, "Nordenskiöld Land", false, days))),
            told,
        )
    }

    @Test
    fun `R52 a day with no forecast, or none for a region crossed, is untold`() {
        // The list has two days, and the second says nothing of Jotunheimen.
        val told = along(shownAll()).avalanche
        assertEquals(listOf(TOMORROW, AFTER), told.untold)
        assertEquals(
            listOf("3003" to listOf(3, 2, null), "3028" to listOf(2, null, null)),
            told.found.map { one ->
                one.id to one.days.map { it.level }
            },
        )
        // A route that leaves Jotunheimen alone is told of the second day.
        assertEquals(listOf(AFTER), along(shownAll(), warnedLine(10.2 to 60.5, 10.4 to 60.5)).avalanche.untold)
    }

    @Test
    fun `R52 nothing is told of a source that is not to be had, or of avalanche with no areas`() {
        val none = SourceAlong(untold = threeDays)
        val down =
            along(shownAll(ShownAvalanche(SourceState.UNAVAILABLE), flood = ShownAreas(SourceState.UNAVAILABLE)))
        assertEquals(none, down.avalanche)
        assertEquals(none, down.flood)
        assertEquals(none, along(shownAll(shownAvalanche().copy(regions = null))).avalanche)
        assertEquals(SourceAlong(), along(shownAll()).weather)
        assertEquals(none, along(shownAll(weather = ShownAreas(SourceState.UNAVAILABLE))).weather)
    }

    @Test
    fun `R52 a flood warning crossed is listed with its days, and one with no area of every route`() {
        val flood =
            shownAreas(
                listOf(flood(7, 3, "Here"), flood(8, 4, "Away")),
                mapOf("7" to square(10.0, 60.0), "8" to square(20.0, 60.0)),
            )
        val told = along(shownAll(flood = flood, landslide = shownAreas(listOf(flood(9, 2, "Somewhere")))))

        val days = listOf(CrossingDay(TODAY, 3), CrossingDay(TOMORROW, 3))
        assertEquals(SourceAlong(listOf(Crossing(Source.FLOOD, "7", 3, "Here", false, days))), told.flood)
        assertEquals(listOf("9" to true), told.landslide.found.map { it.id to it.everywhere })

        val ran =
            flood(9).copy(
                from =
                    no.turlink.app.warnings
                        .at("2026-12-23T06:00:00Z"),
                to = NOW - 1,
            )
        assertEquals(SourceAlong(), along(shownAll(flood = shownAreas(listOf(ran)))).flood)
    }

    @Test
    fun `R52 days of a warning whose area is on its way, or may have grown, are untold`() {
        val waiting = shownAreas(listOf(flood(7))).copy(areas = false, pending = true)
        assertEquals(SourceAlong(untold = listOf(TODAY, TOMORROW)), along(shownAll(flood = waiting)).flood)

        val held =
            shownAreas(listOf(flood(7), flood(8)), mapOf("7" to square(10.0, 60.0), "8" to square(20.0, 60.0)))
                .copy(pending = true)
        val told = along(shownAll(flood = held)).flood
        assertEquals(listOf("7"), told.found.map { it.id })
        assertEquals(listOf(TODAY, TOMORROW), told.untold)
    }

    @Test
    fun `R52 a day past what an old or an early list was asked for is untold`() {
        val old = shownAreas<AreaWarning>().copy(state = SourceState.OLD)
        assertEquals(threeDays, along(shownAll(flood = old)).flood.untold)
        val early =
            shownAreas<AreaWarning>().copy(
                fetched =
                    no.turlink.app.warnings
                        .at("2026-12-23T12:00:00Z"),
            )
        assertEquals(listOf(AFTER), along(shownAll(flood = early)).flood.untold)
        assertTrue(along(shownAll(), warnedLine()).avalanche.found.isEmpty())
    }
}
