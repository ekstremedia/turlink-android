package no.turlink.app.ui.map

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import kotlin.math.roundToInt

/**
 * A label of the bar: it goes to a second line only between words. Where its longest word is wider than the room, as a long word in very
 * large text is, the whole label is drawn that much smaller instead of being broken in the middle of the word.
 *
 * It is fitted while it is laid out, not composed anew for the room, so that a row may ask it how high it will be.
 */
@Composable
internal fun WordsText(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    textAlign: TextAlign = TextAlign.Center,
) = WordsText(AnnotatedString(text), style, modifier, color, textAlign)

/** [WordsText] for one with spans of its own, as a number whose digits are as wide as each other: it is measured as it is drawn. */
@Composable
internal fun WordsText(
    text: AnnotatedString,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    textAlign: TextAlign = TextAlign.Center,
    /** Down to this share of its size the whole label is kept on one line before it goes to a second. */
    smallestLine: Float = 1f,
) {
    val measurer = rememberTextMeasurer()
    Text(
        text,
        style = style,
        color = color,
        textAlign = textAlign,
        modifier =
            modifier.layout { measurable, constraints ->
                // A pixel over, so that rounding cannot break the word after all.
                val longest = text.words().maxOf { measurer.measure(it, style, softWrap = false, maxLines = 1).size.width } + 1
                val room = constraints.maxWidth
                val whole = if (smallestLine < 1f) measurer.measure(text, style, softWrap = false, maxLines = 1).size.width + 1 else longest
                // What has to fit on a line: all of it where that takes no more than [smallestLine], else its longest word.
                val line = if (whole * smallestLine <= room) whole else longest
                val share = if (constraints.hasBoundedWidth && line > room) room.toFloat() / line else 1f
                val words =
                    if (share < 1f) constraints.copy(minWidth = 0, maxWidth = line, maxHeight = Constraints.Infinity) else constraints
                val placed = measurable.measure(words)
                val width = constraints.constrainWidth((placed.width * share).roundToInt())
                val height = constraints.constrainHeight((placed.height * share).roundToInt())
                layout(width, height) {
                    placed.placeWithLayer(0, 0) {
                        scaleX = share
                        scaleY = share
                        transformOrigin = TransformOrigin(0f, 0f)
                    }
                }
            },
    )
}

/** The words between the spaces, each with its spans. */
private fun AnnotatedString.words(): List<AnnotatedString> {
    val ends = text.indices.filter { text[it] == ' ' } + text.length
    return ends.mapIndexed { at, end -> subSequence(if (at == 0) 0 else ends[at - 1] + 1, end) }
}
