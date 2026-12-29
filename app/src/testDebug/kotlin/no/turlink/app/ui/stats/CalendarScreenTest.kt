package no.turlink.app.ui.stats

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import no.turlink.app.stats.Best
import no.turlink.app.stats.Coverage
import no.turlink.app.stats.Day
import no.turlink.app.stats.DayDetail
import no.turlink.app.stats.Detail
import no.turlink.app.stats.Overview
import no.turlink.app.stats.Records
import no.turlink.app.stats.StatsReader
import no.turlink.app.stats.Values
import no.turlink.app.stats.Walk
import no.turlink.app.ui.theme.TurLinkForestTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The adjustable ridge reads only occupied buckets. Records open days or an owner's walk. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w360dp-h740dp")
class CalendarScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val date = "2026-01-31"
    private val values = Values(2000, 2200, null, 0, 120)
    private val covered = Coverage(1, 0, 1)
    private val days = listOf(Day("2026-01-01", values, 1, covered), Day(date, values, 1, covered))
    private val records = Records(Best(2000, "walk"), null, Best(0, date), null, null)
    private val stats = Overview(days, emptyMap(), emptyMap(), records, null)
    private val walked = DayDetail(mapOf(10 to values), listOf(Walk("walk", "Test", 2000, 2000, false)))
    private val month = MonthRead(StatsReader.Read(Detail("2026-01", mapOf(date to walked)))) {}
    private var key by mutableStateOf("2026-01")
    private var anchor by mutableStateOf("")
    private var opened = ""

    private fun node(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)

    private fun show(overview: Overview = stats) {
        compose.setContent {
            TurLinkForestTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Calendar(overview, key, anchor, date, StatsWords(LocalContext.current), true, month, { opened = it }) { target, keep ->
                        key = target
                        anchor = keep
                    }
                }
            }
        }
    }

    @Test
    fun `a screen reader can select a peak and open the walk with the same action as touch`() {
        show()
        node("stats-value").assertTextEquals("4 km")
        node("stats-ridge").performSemanticsAction(SemanticsActions.SetProgress) { check(it(2f)) }
        node("stats-value").assertTextEquals("2 km")
        node("stats-peak-open").performClick()
        compose.runOnIdle { assertEquals(date, key) }
        node("stats-walk-walk").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("walk", opened) }
    }

    @Test
    fun `small accessibility adjustments can select and leave a lone peak`() {
        show(stats.copy(days = days.takeLast(1)))
        node("stats-peak-open").assertDoesNotExist()
        node("stats-ridge").performSemanticsAction(SemanticsActions.SetProgress) { check(it(0.05f)) }
        node("stats-peak-open").assertExists()
        node("stats-ridge").performSemanticsAction(SemanticsActions.SetProgress) { check(it(0.95f)) }
        node("stats-peak-open").assertDoesNotExist()
    }

    @Test
    fun `interior dates sit under their peak even in a long month`() {
        show()
        val ridge = node("stats-ridge").fetchSemanticsNode().boundsInRoot
        val day = compose.onNodeWithText("22", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertEquals(ridge.left + ridge.width * 21.5f / 31, day.center.x, 1f)
    }

    @Test
    fun `metric changes keep unknown steps distinct from zero and a record opens its day`() {
        show()
        node("stats-metric-2").performClick()
        node("stats-value").assertTextEquals("Not measured")
        node("stats-metric-3").performClick()
        node("stats-value").assertTextEquals("0 m")
        node("stats-metric-4").performClick()
        node("stats-value").assertTextEquals("≈ 240 kcal")
        node("stats-all").performClick()
        node("stats-record-climb").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(date, key) }
        node("stats-value").assertTextEquals("≈ 120 kcal")
    }

    @Test
    fun `touches nearest the edges find the first and last walks, and ties prefer the earlier one`() {
        val active = listOf(4, 7, 19)
        assertEquals(4, nearestPeak(active, 24, 0f))
        assertEquals(4, nearestPeak(active, 24, 0.25f))
        assertEquals(7, nearestPeak(active, 24, 0.32f))
        assertEquals(19, nearestPeak(active, 24, 1f))
    }
}
