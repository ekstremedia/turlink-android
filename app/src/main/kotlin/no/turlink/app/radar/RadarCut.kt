package no.turlink.app.radar

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The most pixels cut from a picture to be drawn. A wider part is made smaller: the screen shows it smaller too. Half the web's, because
 * a walk may be recorded in the same process.
 */
const val MOST_DRAWN = 750_000

/** Under this opacity a pixel is no precipitation: what no radar sees, which the pictures have a grey for, and all that lies outside Norway. */
private const val STRONG = 128

/** How much smaller than the picture a part is drawn. */
internal fun scaleOf(part: Part): Double = min(1.0, sqrt(MOST_DRAWN / part.pixels.toDouble()))

/**
 * A part of a picture as large as it is drawn, with the palette's number of each pixel: a byte where a bitmap has four, so an hour of them
 * is 10 MB at the most. Colours come first when it is painted ([RadarPainter]).
 */
class RadarCut internal constructor(
    val width: Int,
    val height: Int,
    internal val numbers: ByteArray,
    internal val palette: IntArray,
)

/**
 * Cuts [part] out. Where it is made smaller, **the strongest of the pixels that become one is kept**: heavy, moderate, light, not seen,
 * and dry last, which is the order of their opacity. A shower of one kilometre is then still there with all of Norway in view.
 */
fun RadarPicture.cut(part: Part): RadarCut {
    val scale = scaleOf(part)
    val wide = max(1, floor(part.width * scale).toInt())
    val high = max(1, floor(part.height * scale).toInt())
    val palette = IntArray(numbers, ::colour)
    val strength = IntArray(palette.size) { palette[it] ushr 24 }
    val weakest = strength.indices.minBy { strength[it] }
    val cut = ByteArray(wide * high) { weakest.toByte() }
    val columns = IntArray(part.width) { (it.toLong() * wide / part.width).toInt() }
    rows(part) { y, line ->
        val row = (y.toLong() * high / part.height).toInt() * wide
        for (x in line.indices) {
            val at = row + columns[x]
            if (strength[line[x].toInt() and 255] > strength[cut[at].toInt() and 255]) cut[at] = line[x]
        }
    }
    return RadarCut(wide, high, cut, palette)
}

/**
 * Paints a picture, or two added up on the way from one to the other, each by its share: a colour that is in both stands still. Two
 * layers that fade over each other would pale there half way.
 *
 * **Only precipitation is painted.** The grey the pictures have where no radar sees lay as large tiles over half the map (D92): the strip
 * says instead that the radar does not see it all ([RadarNote.UnseenSome]).
 *
 * Every pair of numbers is worked out once, and a pixel is then a look in that table. Not for two threads at a time.
 */
class RadarPainter {
    private var table = IntArray(0)

    /** Writes the pixels of [share] of the way from [from] to [to], which are cut alike, as a bitmap has them in memory. */
    fun paint(
        from: RadarCut,
        to: RadarCut,
        share: Float,
        into: IntArray,
    ) {
        val many = to.palette.size
        if (table.size != from.palette.size * many) table = IntArray(from.palette.size * many)
        for (a in from.palette.indices) {
            for (b in to.palette.indices) table[a * many + b] = mixed(wet(from.palette[a]), wet(to.palette[b]), share)
        }
        val first = from.numbers
        val second = to.numbers
        val colours = table
        for (i in first.indices) into[i] = colours[(first[i].toInt() and 255) * many + (second[i].toInt() and 255)]
    }

    private fun wet(colour: Int): Int = if (colour ushr 24 < STRONG) 0 else colour

    /** `0xAABBGGRR` with the colours multiplied by the opacity: how `ARGB_8888` lies in memory. */
    private fun mixed(
        from: Int,
        to: Int,
        share: Float,
    ): Int {
        fun part(shift: Int): Int {
            fun of(colour: Int): Float {
                val opacity = colour ushr 24
                return if (shift == 24) opacity.toFloat() else (colour ushr shift and 255) * opacity / 255f
            }
            return (of(from) * (1 - share) + of(to) * share).roundToInt()
        }
        return (part(24) shl 24) or (part(0) shl 16) or (part(8) shl 8) or part(16)
    }
}
