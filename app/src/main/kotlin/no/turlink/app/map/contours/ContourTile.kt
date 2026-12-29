package no.turlink.app.map.contours

import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

/**
 * A vector tile (Mapbox Vector Tile 2) of contour lines, with the layer and the fields the web's maplibre-contour writes, so that the
 * same layers draw it: layer `contours`, `ele` in metres and `level` (1 for a major line, 0 for the others).
 */
object ContourTile {
    const val LAYER = "contours"
    const val EXTENT = 4096

    /**
     * [lines] by their height, each as x,y pairs in the grid units of a grid [cells] wide; every [major] metres is a major line.
     */
    fun encode(
        lines: Map<Int, List<FloatArray>>,
        cells: Int,
        major: Int,
    ): ByteArray {
        val scale = EXTENT.toFloat() / cells
        val values = LinkedHashMap<Int, Int>()

        fun value(number: Int) = values.getOrPut(number) { values.size }
        val features = ByteArrayOutputStream()
        lines.toSortedMap().forEach { (ele, parts) ->
            val geometry = geometry(parts, scale)
            if (geometry.size() == 0) return@forEach
            val tags = ByteArrayOutputStream()
            tags.varint(0)
            tags.varint(value(ele))
            tags.varint(1)
            tags.varint(value(if (ele % major == 0) 1 else 0))
            val feature = ByteArrayOutputStream()
            feature.bytes(FEATURE_TAGS, tags)
            feature.number(FEATURE_TYPE, LINE_STRING)
            feature.bytes(FEATURE_GEOMETRY, geometry)
            features.bytes(LAYER_FEATURE, feature)
        }
        if (features.size() == 0) return ByteArray(0)
        val layer = ByteArrayOutputStream()
        layer.number(LAYER_VERSION, 2)
        layer.text(LAYER_NAME, LAYER)
        features.writeTo(layer)
        layer.text(LAYER_KEY, "ele")
        layer.text(LAYER_KEY, "level")
        values.keys.forEach { number ->
            val written = ByteArrayOutputStream()
            // A signed number, zigzagged: below the sea is possible.
            written.number(VALUE_SINT, zigzag(number))
            layer.bytes(LAYER_VALUE, written)
        }
        layer.number(LAYER_EXTENT, EXTENT)
        return ByteArrayOutputStream().also { it.bytes(TILE_LAYER, layer) }.toByteArray()
    }

    /** Move to the first point, then lines to the others, each as the step from the point before. */
    private fun geometry(
        parts: List<FloatArray>,
        scale: Float,
    ): ByteArrayOutputStream {
        val out = ByteArrayOutputStream()
        var x = 0
        var y = 0
        val steps = ByteArrayOutputStream()
        for (part in parts) {
            if (part.size < 4) continue
            val startX = (part[0] * scale).roundToInt()
            val startY = (part[1] * scale).roundToInt()
            var atX = startX
            var atY = startY
            var count = 0
            steps.reset()
            var i = 2
            while (i < part.size) {
                val nextX = (part[i] * scale).roundToInt()
                val nextY = (part[i + 1] * scale).roundToInt()
                if (nextX != atX || nextY != atY) {
                    steps.varint(zigzag(nextX - atX))
                    steps.varint(zigzag(nextY - atY))
                    atX = nextX
                    atY = nextY
                    count++
                }
                i += 2
            }
            if (count == 0) continue
            out.varint(command(MOVE_TO, 1))
            out.varint(zigzag(startX - x))
            out.varint(zigzag(startY - y))
            out.varint(command(LINE_TO, count))
            steps.writeTo(out)
            x = atX
            y = atY
        }
        return out
    }

    private fun command(
        id: Int,
        count: Int,
    ) = (count shl 3) or id

    private fun zigzag(number: Int) = (number shl 1) xor (number shr 31)

    private fun ByteArrayOutputStream.varint(number: Int) {
        var rest = number
        while (rest and 0x7f.inv() != 0) {
            write((rest and 0x7f) or 0x80)
            rest = rest ushr 7
        }
        write(rest)
    }

    private fun ByteArrayOutputStream.number(
        field: Int,
        value: Int,
    ) {
        varint(field shl 3)
        varint(value)
    }

    private fun ByteArrayOutputStream.bytes(
        field: Int,
        content: ByteArrayOutputStream,
    ) {
        varint((field shl 3) or LENGTH_DELIMITED)
        varint(content.size())
        content.writeTo(this)
    }

    private fun ByteArrayOutputStream.text(
        field: Int,
        text: String,
    ) = bytes(field, ByteArrayOutputStream().apply { write(text.toByteArray()) })

    private const val LENGTH_DELIMITED = 2
    private const val TILE_LAYER = 3
    private const val LAYER_NAME = 1
    private const val LAYER_FEATURE = 2
    private const val LAYER_KEY = 3
    private const val LAYER_VALUE = 4
    private const val LAYER_EXTENT = 5
    private const val LAYER_VERSION = 15
    private const val FEATURE_TAGS = 2
    private const val FEATURE_TYPE = 3
    private const val FEATURE_GEOMETRY = 4
    private const val VALUE_SINT = 6
    private const val LINE_STRING = 2
    private const val MOVE_TO = 1
    private const val LINE_TO = 2
}
