package no.turlink.app.ui.stats

import androidx.test.core.app.ApplicationProvider
import no.turlink.app.stats.Comparison
import no.turlink.app.stats.Coverage
import no.turlink.app.stats.Peak
import no.turlink.app.stats.Period
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** GET stats. The ridge, comparison and walk summary use the website's metric thresholds and words. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en")
class StatsWordsTest {
    private val words get() = StatsWords(ApplicationProvider.getApplicationContext())

    @Test
    fun `distance changes precision at one and ten kilometres and time rounds to the nearest minute`() {
        val words = words
        assertEquals("999 m", words.format(0, 999))
        assertEquals("1 km", words.format(0, 1000))
        assertEquals("1.01 km", words.format(0, 1005))
        assertEquals("10.1 km", words.format(0, 10050))
        assertEquals("59 s", words.format(1, 59))
        assertEquals("1 min", words.format(1, 60))
        assertEquals("59 min", words.format(1, 3569))
        assertEquals("1 h 0 min", words.format(1, 3570))
        assertEquals("-123 m", words.format(3, -123))
        assertEquals("≈ 196 kcal", words.format(4, 196))
    }

    @Test
    fun `only partial coverage needs a label and never turns unknown steps into zero`() {
        val words = words
        val coverage = Coverage(3, 1, 3)
        assertEquals("Not measured", words.format(2, null))
        assertEquals("0", words.format(2, 0))
        assertEquals("Measured on 1 of 3 walks", words.coverage(2, coverage))
        assertNull(words.coverage(2, Coverage(3, 0, 3)))
        assertNull(words.coverage(3, coverage))
        assertNull(words.coverage(0, coverage))
        assertNull(words.coverage(4, null))
    }

    @Test
    fun `labels cover an hour, a clipped week, a month and the prior comparison range`() {
        val words = words
        assertEquals("00:00", words.hour(24))
        assertEquals("09:00", words.label("9"))
        assertEquals("All time", words.label("all"))
        assertEquals("Feb 26 – Mar 3", words.peak(Period.YEAR, Peak("2024-02-26", "2024-03-03", "", null)))
        assertEquals("February 2024", words.peak(Period.ALL, Peak("2024-02-01", "2024-02-29", "", null)))
        assertEquals("200 m less than February 2024", words.compare(0, Comparison(-200, "2024-02", "2024-02-29", false)))
        assertEquals("Same as 2023", words.compare(2, Comparison(0, "2023", "2023-12-31", false)))
        assertEquals("1 km more than Feb 1 – February 29, 2024", words.compare(0, Comparison(1000, "2024-02", "2024-02-29", true)))
    }

    @Test
    @Config(qualifiers = "nb")
    fun `Bokmal lists grouped steps and decimal kilometres`() {
        assertEquals("Ikke målt", words.format(2, null))
        assertEquals("1\u00a0234", words.format(2, 1234))
        assertEquals("1,01 km", words.format(0, 1005))
    }

    @Test
    @Config(qualifiers = "nn")
    fun `Nynorsk uses its own coverage and missing-reading text`() {
        assertEquals("Ikkje målt", words.format(2, null))
        assertEquals("Målt på 2 av 3 turar", words.coverage(3, Coverage(3, 0, 2)))
    }

    @Test
    @Config(qualifiers = "es")
    fun `Spanish groups only from five digits and includes de before the year`() {
        assertEquals("Sin datos", words.format(2, null))
        assertEquals("1234", words.format(2, 1234))
        assertEquals("12.345", words.format(2, 12345))
        assertEquals("febrero de 2024", words.label("2024-02"))
    }
}
