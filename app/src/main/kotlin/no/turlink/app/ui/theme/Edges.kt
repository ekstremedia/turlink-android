package no.turlink.app.ui.theme

import androidx.compose.foundation.layout.offset
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** The room Material keeps beside the words of a text button, and round the picture of an icon button: a target with no edge to be seen. */
val AroundWords = 12.dp

/**
 * For a button of words or a picture alone at the start of a line: what is seen of it stands on the line that everything else does, and its
 * target reaches into the margin (rule 2 of the website's `docs/design.md`).
 */
fun Modifier.wordsAtStart(): Modifier = offset(x = -AroundWords)

/** As [wordsAtStart], for one that ends a line. */
fun Modifier.wordsAtEnd(): Modifier = offset(x = AroundWords)
