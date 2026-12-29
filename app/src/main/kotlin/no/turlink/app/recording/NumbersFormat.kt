package no.turlink.app.recording

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

/**
 * The words and numbers of the map screen that are not a translated sentence (map-screen R36): the running time, the distance,
 * the ascent and the height, written in the person's language. A port of `resources/js/record/format.ts`; `NumbersFormatTest`
 * pins the contract's table of examples in all four languages.
 *
 * The app writes the numbers itself instead of asking the platform's formatter: the grouping rules the contract table fixes
 * (`es` does not group four digits) differ between devices' ICU versions and between the JVM and Android, and one table that every
 * client pins is worth more than following whatever the phone happens to ship.
 */
object NumbersFormat {
    /** The no-break space between a number and its unit: the number never ends a line without it. */
    private const val NBSP = '\u00a0'

    /** What stands where a number is unknown (an en dash). */
    const val NONE = "–"

    /** How one language writes a decimal number. */
    class Style(
        val decimal: Char,
        val group: Char,
        /** Groups are written from this many integer digits: `es` does not group four digits, it groups five. */
        val groupFrom: Int,
    )

    /** The style of a language tag (`nb`, `nn`, `en`, `es`); an unknown tag is Bokmål, the app's default. */
    fun style(languageTag: String): Style =
        when (languageTag.substringBefore('-').lowercase()) {
            "en" -> Style('.', ',', 4)
            "es" -> Style(',', '.', 5)
            else -> Style(',', NBSP, 4)
        }

    /** The running time as `hh:mm:ss`: whole seconds floored, hours at least two digits, no locale, never negative. */
    fun runningTime(elapsedMs: Long): String {
        val seconds = maxOf(0L, elapsedMs / 1000)
        // `Locale.ROOT`: the digits are ASCII on every phone (an Arabic or Hindi locale would write others).
        return String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    }

    /** The distance while recording, in the finish dialog and in a review: kilometres with two decimals, also under a kilometre. */
    fun distanceKm(
        metres: Double,
        style: Style,
    ): String = "${number(maxOf(0.0, metres) / 1000, 2, 2, style)}${NBSP}km"

    /** How far it is to somewhere, while one walks: kilometres with one decimal (R27; under a kilometre `FollowText.way` has metres). */
    fun wayKm(
        metres: Double,
        style: Style,
    ): String = "${number(metres / 1000, 1, 1, style)}${NBSP}km"

    /** The distance in a list (the finder's rows): kilometres with at most one decimal, a trailing zero dropped. */
    fun listDistance(
        metres: Double,
        style: Style,
    ): String = "${number(maxOf(0.0, metres) / 1000, 0, 1, style)}${NBSP}km"

    /** A whole number, as a count of rows. */
    fun whole(
        value: Int,
        style: Style,
    ): String = number(value.toDouble(), 0, 0, style)

    /** An ascent or a height: whole metres, a no-break space and `m`, or an en dash for none (null, or not a number). */
    fun metres(
        metres: Double?,
        style: Style,
    ): String {
        if (metres == null || !metres.isFinite()) return NONE
        return "${number(Numbers.wholeMetres(metres).toDouble(), 0, 0, style)}${NBSP}m"
    }

    /** The four numbers, written (R36). */
    data class Text(
        val time: String,
        val distance: String,
        val ascent: String,
        val height: String,
    )

    fun text(
        numbers: Numbers.Live,
        style: Style,
    ): Text =
        Text(
            time = runningTime(numbers.timeMs),
            distance = distanceKm(numbers.distanceM, style),
            ascent = metres(numbers.ascentM, style),
            height = metres(numbers.heightM, style),
        )

    /** The longest name a trip may have: the server's limit (`api.error.invalid` above it). */
    const val TRIP_NAME_MAX = 120

    /**
     * What the person typed as a trip's name, made fit for the server (R37): control characters (a pasted line break) and lone
     * UTF-16 surrogates become a space, the ends are trimmed, and it is cut to 120 characters as the server counts them (a
     * character, not a UTF-16 unit). The server refuses a name with a control character with a `4xx` of the very request that
     * ends the trip, which would mark the whole walk as refused, so the device never sends one. Empty when nothing is left:
     * no name is sent and the server names the trip.
     */
    fun tidyName(typed: String): String {
        val builder = StringBuilder()
        var i = 0
        while (i < typed.length) {
            val c = typed[i]
            when {
                Character.isHighSurrogate(c) && i + 1 < typed.length && Character.isLowSurrogate(typed[i + 1]) -> {
                    builder.append(c).append(typed[i + 1])
                    i += 1
                }
                Character.isSurrogate(c) || Character.getType(c) == Character.CONTROL.toInt() -> builder.append(' ')
                else -> builder.append(c)
            }
            i += 1
        }
        val whole = builder.toString().trim()
        val codePoints = whole.codePoints().limit(TRIP_NAME_MAX.toLong()).toArray()
        return String(codePoints, 0, codePoints.size).trim()
    }

    /**
     * What the finish dialog's name field keeps while the person types: at most [TRIP_NAME_MAX] characters as the server counts
     * them, and nothing else changed (a space typed between two words must stay; the rest is [tidyName]'s, when the name is saved).
     */
    fun limitName(typed: String): String {
        if (typed.codePointCount(0, typed.length) <= TRIP_NAME_MAX) return typed
        return typed.substring(0, typed.offsetByCodePoints(0, TRIP_NAME_MAX))
    }

    /** [value] with between [min] and [max] decimals, half up, grouped and punctuated as [style] says. */
    internal fun number(
        value: Double,
        min: Int,
        max: Int,
        style: Style,
    ): String {
        // The shortest decimal text that reads back as the double (`valueOf`), rounded half up: that is how the web's
        // `Intl.NumberFormat` rounds (ICU works from the shortest text, mode "halfExpand"), so 1.005 is "1.01" there as here, and 2.675 is
        // "2.68". `BigDecimal(value)`, the exact binary value, would give "1.00" and "2.67" like `toFixed`, which the web does not.
        // `NumbersFormatTest` pins half-way rows measured against the web's own formatter.
        var text = BigDecimal.valueOf(value).setScale(max, RoundingMode.HALF_UP).toPlainString()
        if (max > min && text.contains('.')) {
            // Drop trailing zeros down to the minimum number of decimals.
            val keep = text.indexOf('.') + 1 + min
            text = text.substring(0, keep) + text.substring(keep).trimEnd('0')
            text = text.trimEnd('.')
        }
        val whole = text.substringBefore('.')
        val fraction = text.substringAfter('.', "")
        val grouped =
            if (whole.length >= style.groupFrom) {
                whole
                    .reversed()
                    .chunked(3)
                    .joinToString(style.group.toString())
                    .reversed()
            } else {
                whole
            }
        return if (fraction.isEmpty()) grouped else "$grouped${style.decimal}$fraction"
    }
}
