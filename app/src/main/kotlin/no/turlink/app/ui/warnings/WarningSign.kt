package no.turlink.app.ui.warnings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import no.turlink.app.ui.map.pathOf
import no.turlink.app.ui.theme.WarningColors

/** The web's triangle, its "!", and where its number's line stands, in its own 24 units. */
private const val TRIANGLE = "m21.73 18-8-14a2 2 0 0 0-3.48 0l-8 14A2 2 0 0 0 4 21h16a2 2 0 0 0 1.73-3"
private const val MARK = "M12 9.5v4.5M12 17.5v.01"
private const val NUMBER_BASELINE = 18.5f
private const val UNITS = 24f

/**
 * The danger warnings' sign (map-screen R52), on the weather chip and in the forecast panel: a triangle in the level's colour
 * with "!" or, for several warnings, their number. It says nothing by itself: what it stands in names the warnings and their
 * levels, so that no level is told by its colour alone. Level 0, a colour of MET's nobody here knows, is grey.
 *
 * It is a picture, as high and wide at every text size, and its number with it.
 */
@Composable
internal fun WarningSign(
    level: Int,
    modifier: Modifier = Modifier,
    count: Int = 1,
) {
    // A thin ring of the ink, so that the darkest stands out on the dark glass.
    val ink = MaterialTheme.colorScheme.onSurface
    val fill = WarningColors.of(level)
    val on = WarningColors.on(level)
    val measurer = rememberTextMeasurer()
    Canvas(modifier.size(24.dp)) {
        val unit = size.width / UNITS
        withTransform({ scale(unit, unit, pivot = Offset.Zero) }) {
            drawPath(pathOf(TRIANGLE), fill)
            drawPath(pathOf(TRIANGLE), ink, style = Stroke(1f, join = StrokeJoin.Round))
            if (count <= 1) drawPath(pathOf(MARK), on, style = Stroke(2.4f, cap = StrokeCap.Round))
        }
        if (count > 1) {
            val style = TextStyle(color = on, fontSize = (11f * unit).toSp(), fontWeight = FontWeight.Bold)
            val number = measurer.measure("$count", style)
            val top = NUMBER_BASELINE * unit - number.firstBaseline
            drawText(number, topLeft = Offset((size.width - number.size.width) / 2, top))
        }
    }
}
