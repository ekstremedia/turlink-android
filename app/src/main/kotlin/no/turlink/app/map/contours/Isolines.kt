package no.turlink.app.map.contours

import kotlin.math.abs
import kotlin.math.floor

/** Heights in metres on a square grid of [side] by [side] points, row by row from the north west. NaN where none is known. */
class HeightGrid(
    val side: Int,
    val metres: FloatArray,
)

/**
 * Lines of equal height through a [HeightGrid], by marching squares. A line is a run of x,y pairs in grid units; it walks with the
 * higher ground on its right, so that the pieces of neighbouring cells join end to start.
 */
object Isolines {
    /** Sides of a cell: the edge a piece of a line comes in by and the one it leaves by. */
    private const val T = 0
    private const val R = 1
    private const val B = 2
    private const val L = 3

    /**
     * The pieces of each of the sixteen cases, as from,to pairs. A corner at or above the level is a bit: north west 8, north east 4,
     * south east 2, south west 1. The two saddles (5 and 10) are decided by the middle of the cell and are not here.
     */
    private val PIECES =
        arrayOf(
            intArrayOf(),
            intArrayOf(L, B),
            intArrayOf(B, R),
            intArrayOf(L, R),
            intArrayOf(R, T),
            intArrayOf(),
            intArrayOf(B, T),
            intArrayOf(L, T),
            intArrayOf(T, L),
            intArrayOf(T, B),
            intArrayOf(),
            intArrayOf(T, R),
            intArrayOf(R, L),
            intArrayOf(R, B),
            intArrayOf(B, L),
            intArrayOf(),
        )

    /** The lines of every multiple of [interval] metres that crosses the grid, by their height. */
    fun of(
        grid: HeightGrid,
        interval: Int,
    ): Map<Int, List<FloatArray>> {
        val side = grid.side
        val cells = side - 1
        // Per height, the pieces as from-edge and to-edge numbers of the whole grid.
        val pieces = HashMap<Int, IntList>()
        val heights = grid.metres
        for (row in 0 until cells) {
            for (col in 0 until cells) {
                val at = row * side + col
                val nw = heights[at]
                val ne = heights[at + 1]
                val sw = heights[at + side]
                val se = heights[at + side + 1]
                if (nw.isNaN() || ne.isNaN() || sw.isNaN() || se.isNaN()) continue
                val low = minOf(nw, ne, minOf(sw, se))
                val high = maxOf(nw, ne, maxOf(sw, se))
                var level = (floor(low / interval).toInt() + 1) * interval
                while (level <= high) {
                    val case =
                        (if (nw >= level) 8 else 0) or (if (ne >= level) 4 else 0) or
                            (if (se >= level) 2 else 0) or (if (sw >= level) 1 else 0)
                    val here =
                        when (case) {
                            5 -> if ((nw + ne + sw + se) / 4 >= level) intArrayOf(L, T, R, B) else intArrayOf(R, T, L, B)
                            10 -> if ((nw + ne + sw + se) / 4 >= level) intArrayOf(T, R, B, L) else intArrayOf(T, L, B, R)
                            else -> PIECES[case]
                        }
                    if (here.isNotEmpty()) {
                        val list = pieces.getOrPut(level) { IntList() }
                        for (side2 in here) list.add(edge(row, col, side2, side))
                    }
                    level += interval
                }
            }
        }
        return pieces.mapValues { (level, list) -> joined(grid, level, list) }
    }

    /** Edges are numbered over the whole grid: two for each point, the one eastwards (even) and the one southwards (odd). */
    private fun edge(
        row: Int,
        col: Int,
        which: Int,
        side: Int,
    ): Int =
        when (which) {
            T -> 2 * (row * side + col)
            B -> 2 * ((row + 1) * side + col)
            L -> 2 * (row * side + col) + 1
            else -> 2 * (row * side + col + 1) + 1
        }

    private fun joined(
        grid: HeightGrid,
        level: Int,
        pieces: IntList,
    ): List<FloatArray> {
        val next = HashMap<Int, Int>(pieces.size)
        val ends = HashSet<Int>(pieces.size)
        var i = 0
        while (i < pieces.size) {
            next[pieces[i]] = pieces[i + 1]
            ends.add(pieces[i + 1])
            i += 2
        }
        val lines = ArrayList<FloatArray>()

        fun walk(start: Int) {
            val points = FloatList()
            var at = start
            point(grid, level, at, points)
            while (true) {
                val to = next.remove(at) ?: break
                point(grid, level, to, points)
                at = to
            }
            lines.add(points.toArray())
        }
        // Open lines first, from their beginnings; what is left are rings.
        var j = 0
        while (j < pieces.size) {
            if (pieces[j] !in ends && pieces[j] in next) walk(pieces[j])
            j += 2
        }
        j = 0
        while (j < pieces.size) {
            if (pieces[j] in next) walk(pieces[j])
            j += 2
        }
        return lines
    }

    private fun point(
        grid: HeightGrid,
        level: Int,
        edge: Int,
        into: FloatList,
    ) {
        val at = edge / 2
        val south = edge % 2 == 1
        val from = grid.metres[at]
        val to = grid.metres[if (south) at + grid.side else at + 1]
        val along = if (to == from) 0f else ((level - from) / (to - from)).coerceIn(0f, 1f)
        val col = (at % grid.side).toFloat()
        val row = (at / grid.side).toFloat()
        into.add(if (south) col else col + along)
        into.add(if (south) row + along else row)
    }

    /** [line] without the points that lie within [tolerance] of the line through those that stay (Douglas and Peucker). */
    fun simplified(
        line: FloatArray,
        tolerance: Float,
    ): FloatArray {
        val count = line.size / 2
        if (count <= 2) return line
        val keep = BooleanArray(count)
        keep[0] = true
        keep[count - 1] = true
        val spans = ArrayList<IntArray>()
        spans.add(intArrayOf(0, count - 1))
        while (spans.isNotEmpty()) {
            val (first, last) = spans.removeAt(spans.lastIndex)
            val ax = line[2 * first]
            val ay = line[2 * first + 1]
            val dx = line[2 * last] - ax
            val dy = line[2 * last + 1] - ay
            val length = dx * dx + dy * dy
            var worst = tolerance * tolerance
            var found = -1
            for (p in first + 1 until last) {
                val px = line[2 * p] - ax
                val py = line[2 * p + 1] - ay
                // A ring's span has no length: the distance is then to its one end.
                val away =
                    if (length == 0f) {
                        px * px + py * py
                    } else {
                        val cross = abs(px * dy - py * dx)
                        cross * cross / length
                    }
                if (away > worst) {
                    worst = away
                    found = p
                }
            }
            if (found >= 0) {
                keep[found] = true
                spans.add(intArrayOf(first, found))
                spans.add(intArrayOf(found, last))
            }
        }
        val out = FloatList()
        for (p in 0 until count) {
            if (keep[p]) {
                out.add(line[2 * p])
                out.add(line[2 * p + 1])
            }
        }
        return out.toArray()
    }

    private class IntList {
        private var values = IntArray(64)
        var size = 0
            private set

        fun add(value: Int) {
            if (size == values.size) values = values.copyOf(size * 2)
            values[size++] = value
        }

        operator fun get(at: Int) = values[at]
    }

    private class FloatList {
        private var values = FloatArray(32)
        private var size = 0

        fun add(value: Float) {
            if (size == values.size) values = values.copyOf(size * 2)
            values[size++] = value
        }

        fun toArray(): FloatArray = values.copyOf(size)
    }
}
