package no.turlink.app.recording

import org.junit.Assert.assertEquals
import org.junit.Test

/** The formats of `docs/map-screen.md` R36, row by row, in the four languages. Every space below is a no-break space. */
class NumbersFormatTest {
    private val nb = NumbersFormat.style("nb")
    private val nn = NumbersFormat.style("nn")
    private val en = NumbersFormat.style("en")
    private val es = NumbersFormat.style("es")
    private val nbsp = "\u00a0"

    @Test
    fun `the running time is hh mm ss, floored, hours at least two digits`() {
        assertEquals("00:00:00", NumbersFormat.runningTime(0))
        assertEquals("00:00:59", NumbersFormat.runningTime(59_999))
        assertEquals("00:59:59", NumbersFormat.runningTime(3_599_000))
        assertEquals("01:00:00", NumbersFormat.runningTime(3_600_000))
        assertEquals("101:00:00", NumbersFormat.runningTime(363_600_000))
        assertEquals("00:00:00", NumbersFormat.runningTime(-5_000))
    }

    @Test
    fun `half-way distances round as the web's formatter rounds them, from the shortest decimal and half up`() {
        // Measured with `new Intl.NumberFormat(language, { minimumFractionDigits: 2, maximumFractionDigits: 2 })` on metres / 1000
        // (Node 26, ICU), the formatter `format.ts` hands its numbers to. `toFixed` and the exact binary value of the double would
        // say 1.00, 1.01 and 2.67 for the first three: the web does not, so neither does the app.
        val rows =
            listOf(
                1_005.0 to ("1,01" to "1"),
                1_015.0 to ("1,02" to "1"),
                2_675.0 to ("2,68" to "2,7"),
                12_345.0 to ("12,35" to "12,3"),
                5.0 to ("0,01" to "0"),
                25.0 to ("0,03" to "0"),
                45.0 to ("0,05" to "0"),
                1_234.5 to ("1,23" to "1,2"),
            )
        for ((metres, expected) in rows) {
            assertEquals("$metres m", "${expected.first}${nbsp}km", NumbersFormat.distanceKm(metres, nb))
            assertEquals("$metres m", "${expected.second}${nbsp}km", NumbersFormat.listDistance(metres, nb))
            assertEquals("$metres m (en)", "${expected.first.replace(',', '.')}${nbsp}km", NumbersFormat.distanceKm(metres, en))
        }
    }

    @Test
    fun `the running time writes ASCII digits whatever the phone's locale is`() {
        val before = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("ar-SA-u-nu-arab"))
            assertEquals("01:02:03", NumbersFormat.runningTime(3_723_000))
        } finally {
            java.util.Locale.setDefault(before)
        }
    }

    @Test
    fun `the distance has two decimals and is always kilometres`() {
        assertEquals("0,00${nbsp}km", NumbersFormat.distanceKm(0.0, nb))
        assertEquals("0,00${nbsp}km", NumbersFormat.distanceKm(4.0, nb))
        assertEquals("0,10${nbsp}km", NumbersFormat.distanceKm(99.0, nb))
        assertEquals("1,50${nbsp}km", NumbersFormat.distanceKm(1_496.0, nb))
        assertEquals("1.50${nbsp}km", NumbersFormat.distanceKm(1_496.0, en))
        assertEquals("12,34${nbsp}km", NumbersFormat.distanceKm(12_344.0, nb))
        assertEquals("0,00${nbsp}km", NumbersFormat.distanceKm(-20.0, nb))
    }

    @Test
    fun `a thousand kilometres and more are grouped as each language does`() {
        assertEquals("1${nbsp}234,50${nbsp}km", NumbersFormat.distanceKm(1_234_500.0, nb))
        assertEquals("1${nbsp}234,50${nbsp}km", NumbersFormat.distanceKm(1_234_500.0, nn))
        assertEquals("1,234.50${nbsp}km", NumbersFormat.distanceKm(1_234_500.0, en))
        assertEquals("1234,50${nbsp}km", NumbersFormat.distanceKm(1_234_500.0, es))
        assertEquals("12${nbsp}345,68${nbsp}km", NumbersFormat.distanceKm(12_345_678.0, nb))
        assertEquals("12${nbsp}345,68${nbsp}km", NumbersFormat.distanceKm(12_345_678.0, nn))
        assertEquals("12,345.68${nbsp}km", NumbersFormat.distanceKm(12_345_678.0, en))
        assertEquals("12.345,68${nbsp}km", NumbersFormat.distanceKm(12_345_678.0, es))
    }

    @Test
    fun `an ascent of a thousand metres and more is grouped as each language does`() {
        assertEquals("1${nbsp}234${nbsp}m", NumbersFormat.metres(1_234.0, nb))
        assertEquals("1${nbsp}234${nbsp}m", NumbersFormat.metres(1_234.0, nn))
        assertEquals("1,234${nbsp}m", NumbersFormat.metres(1_234.0, en))
        assertEquals("1234${nbsp}m", NumbersFormat.metres(1_234.0, es))
        assertEquals("12.345${nbsp}m", NumbersFormat.metres(12_345.0, es))
    }

    @Test
    fun `a distance in a list has at most one decimal and no trailing zero`() {
        assertEquals("3${nbsp}km", NumbersFormat.listDistance(2_960.0, nb))
        assertEquals("2,2${nbsp}km", NumbersFormat.listDistance(2_200.0, nb))
        assertEquals("2.2${nbsp}km", NumbersFormat.listDistance(2_200.0, en))
        assertEquals("0,9${nbsp}km", NumbersFormat.listDistance(940.0, nb))
        assertEquals("1${nbsp}km", NumbersFormat.listDistance(960.0, nb))
    }

    @Test
    fun `an ascent and a height are whole metres, half up, or an en dash`() {
        assertEquals("21${nbsp}m", NumbersFormat.metres(20.6, nb))
        assertEquals("4${nbsp}m", NumbersFormat.metres(3.5, nb))
        assertEquals("3${nbsp}m", NumbersFormat.metres(3.4, nb))
        assertEquals("0${nbsp}m", NumbersFormat.metres(0.0, nb))
        assertEquals("74${nbsp}m", NumbersFormat.metres(74.4, nb))
        assertEquals("–", NumbersFormat.metres(null, nb))
        assertEquals("–", NumbersFormat.metres(Double.NaN, nb))
    }

    @Test
    fun `a language tag with a region is read by its language, and an unknown one is Bokmal`() {
        assertEquals(',', NumbersFormat.style("nb-NO").decimal)
        assertEquals('.', NumbersFormat.style("en-GB").decimal)
        assertEquals('.', NumbersFormat.style("es-ES").group)
        assertEquals(',', NumbersFormat.style("fr").decimal)
    }

    @Test
    fun `the four numbers are written together`() {
        val live = Numbers.Live(3_600_000, 1_496.0, 20.6, null, Numbers.Profile.Waiting)
        assertEquals(NumbersFormat.Text("01:00:00", "1,50${nbsp}km", "21${nbsp}m", "–"), NumbersFormat.text(live, nb))
    }

    @Test
    fun `a typed name loses control characters and is cut to 120 characters`() {
        assertEquals("Fjelltur", NumbersFormat.tidyName("  Fjelltur \n"))
        assertEquals("a b c", NumbersFormat.tidyName("a\nb\u0007c"))
        assertEquals("", NumbersFormat.tidyName(" \n\t "))
        assertEquals(120, NumbersFormat.tidyName("x".repeat(500)).length)
        // 120 characters as the server counts them: a character outside the basic plane is one, not two.
        val cut = NumbersFormat.tidyName("\uD83E\uDD7E".repeat(130))
        assertEquals(120, cut.codePointCount(0, cut.length))
        // A lone surrogate is not text the server accepts.
        assertEquals("a b", NumbersFormat.tidyName("a\uD83Eb"))
    }

    @Test
    fun `the name field stops at 120 characters and otherwise leaves what is typed alone`() {
        assertEquals(" Fjell tur ", NumbersFormat.limitName(" Fjell tur "))
        assertEquals("x".repeat(120), NumbersFormat.limitName("x".repeat(121)))
        val cut = NumbersFormat.limitName("\uD83E\uDD7E".repeat(130))
        assertEquals(120, cut.codePointCount(0, cut.length))
        // Never in the middle of a character: a pair is kept whole or dropped whole.
        assertEquals(0, cut.length % 2)
    }
}
