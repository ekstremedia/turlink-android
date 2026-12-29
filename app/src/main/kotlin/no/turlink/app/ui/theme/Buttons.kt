package no.turlink.app.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SegmentedButtonColors
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** The corners of a button that has a ground or a frame, of a field and of a panel. */
val ButtonShape = RoundedCornerShape(ForestCornerRadius)

/**
 * What most people came to a view to do: one in each (rule 6 of the website's `docs/design.md`). While it cannot be pressed it is faded,
 * as the site fades it. With [danger] it is red, for what cannot be undone.
 */
@Composable
fun MainButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    danger: Boolean = false,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    val ground = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    val ink = if (danger) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary
    Button(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = ButtonShape,
        colors = ButtonDefaults.buttonColors(ground, ink, ground.copy(alpha = 0.38f), ink.copy(alpha = 0.8f)),
        contentPadding = contentPadding,
        content = content,
    )
}

/**
 * Another answer than the main one: framed, with the same corners. Its words are in ink and its frame is the stronger edge, so that one
 * that can be pressed does not look switched off. With [danger] the words are red. [ground] is for one that stands on the map.
 */
@Composable
fun FramedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    danger: Boolean = false,
    ground: Color = Color.Transparent,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    OutlinedButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = ButtonShape,
        colors =
            ButtonDefaults.outlinedButtonColors(
                containerColor = ground,
                contentColor = if (danger) scheme.error else scheme.onSurface,
                disabledContainerColor = ground,
            ),
        border = BorderStroke(1.dp, if (enabled) scheme.outline else scheme.outlineVariant),
        contentPadding = contentPadding,
        content = content,
    )
}

/** A field's edge, clear enough to be seen as a place to write (`--field-edge` of the site's forms). */
@Composable
fun fieldColors(): TextFieldColors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = LocalLook.current.fieldEdge)

/** The parts of a choice of two or three: the chosen one has the ground of every chosen thing, which the theme's own is too pale to be. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun segmentColors(): SegmentedButtonColors =
    SegmentedButtonDefaults.colors(
        activeContainerColor = LocalLook.current.selected,
        activeContentColor = MaterialTheme.colorScheme.onSurface,
        inactiveContainerColor = Color.Transparent,
        inactiveContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    )
