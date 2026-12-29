package no.turlink.app.ui.social

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import no.turlink.app.ui.theme.LocalLook
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** The site's decorative contours for an unavailable trip. They take no trip, location or link data. */
@Composable
internal fun Modifier.contourHeart(
    width: Dp,
    top: Dp,
): Modifier {
    val line = MaterialTheme.colorScheme.outlineVariant
    val accent = MaterialTheme.colorScheme.secondary
    val selected = LocalLook.current.selected
    return drawWithCache {
        val centre = Offset(size.width / 2, top.toPx())
        val scale = width.toPx() / 4000f
        val rings = Path().apply { for (index in 25 downTo 2) ring(index, centre, scale) }
        val halo = Path().apply { ring(1, centre, scale) }
        val heart = Path().apply { ring(0, centre, scale) }
        val thin = Stroke(1.dp.toPx())
        val thick = Stroke(2.dp.toPx())

        // The whole drawing fades towards the foot, including the extra room a large text size needs.
        fun fade(
            ink: Color,
            opacity: Float,
        ): Brush {
            val colour = ink.copy(alpha = ink.alpha * opacity)
            return Brush.verticalGradient(
                // The drawing starts below Back on Android. Fade it in to avoid a cut edge there.
                0f to colour.copy(alpha = 0f),
                0.08f to colour,
                0.3f to colour,
                0.6f to colour.copy(alpha = colour.alpha * 0.4f),
                1f to colour.copy(alpha = 0f),
                endY = size.height,
            )
        }

        val lines = fade(line, 0.7f)
        val haloLine = fade(accent, 0.45f * 0.4f)
        val fill = fade(selected, 0.4f)
        val edge = fade(accent, 0.4f)
        onDrawBehind {
            drawPath(rings, lines, style = thin)
            drawPath(halo, haloLine, style = thin)
            drawPath(heart, fill)
            drawPath(heart, edge, style = thick)
        }
    }
}

/** The 48 quadratic arcs of each ring in the server repository's bin/make-contour-heart.mjs, in its 4000-unit view box. */
private fun Path.ring(
    index: Int,
    centre: Offset,
    scale: Float,
) {
    val radius = 79 + 49 * index + 0.9 * index * index
    val phase = 2.09 - 0.09 * index / (1 + 0.012 * index)
    val points =
        List(48) { step ->
            val a = step / 48.0 * PI * 2
            val r = radius * (1 + 0.2 * sin(2 * a + phase) + 0.11 * sin(3 * a + phase * 1.7) + 0.05 * sin(5 * a + phase * 0.6))
            // Round before doubling, as the SVG does, so the joins fall exactly at the midpoints.
            val x = (r * cos(a) * 2).roundToInt()
            val y = (r * sin(a) * 1.72).roundToInt()
            centre + Offset(2 * x * scale, 2 * y * scale)
        }
    val start = (points.last() + points.first()) / 2f
    moveTo(start.x, start.y)
    points.forEachIndexed { i, point ->
        val end = (point + points[(i + 1) % points.size]) / 2f
        quadraticTo(point.x, point.y, end.x, end.y)
    }
    close()
}
