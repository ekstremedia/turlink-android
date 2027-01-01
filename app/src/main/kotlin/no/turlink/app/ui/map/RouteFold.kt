package no.turlink.app.ui.map

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import no.turlink.app.R
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.MotionPane
import no.turlink.app.ui.theme.WarningColors
import no.turlink.app.ui.theme.WebIcon

/** How a [RouteFold] looks: a row under a hairline, or a strip with an edge in front, in the warnings' orange or in quiet colours. */
internal enum class FoldLook { ROW, WARNING, QUIET }

/**
 * One row of a route's preview that opens in place (`docs/map-screen.md`, "The preview"): a sign, what it holds, a quiet line under it and
 * a chevron, at least 56 dp. What it holds grows out from under it and the rows after it make room, also when more of it is known, all in
 * the app's one motion (R43). A
 * [plain] one has no more to say and is no button. [tag] is the row's id and `{tag}-toggle` its button's. [onTurned] is told of a press that
 * opened or closed it.
 */
@Composable
internal fun RouteFold(
    @DrawableRes icon: Int,
    title: String,
    line: String?,
    tag: String,
    modifier: Modifier = Modifier,
    look: FoldLook = FoldLook.ROW,
    plain: Boolean = false,
    onTurned: (Boolean) -> Unit = {},
    trailing: (@Composable () -> Unit)? = null,
    body: @Composable ColumnScope.() -> Unit,
) {
    var opened by rememberSaveable { mutableStateOf(false) }
    val open = opened && !plain
    val sight = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    val turn = {
        opened = !opened
        onTurned(opened)
        // What opened may stand under the panel's edge, on a phone most often: it is brought into sight, the row's own words with it.
        if (opened) {
            scope.launch {
                delay(Motion.PANE_MS.toLong())
                sight.bringIntoView()
            }
        }
    }
    val strip = look != FoldLook.ROW
    Column(
        modifier
            .fillMaxWidth()
            .bringIntoViewRequester(sight)
            .then(ground(look))
            .testTag(tag),
    ) {
        if (!strip) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier
                    .weight(1f)
                    .then(if (plain) Modifier else Modifier.turns(open, turn).testTag("$tag-toggle"))
                    .heightIn(min = 56.dp)
                    .padding(horizontal = if (strip) StripInset else 0.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // In a strip the sign stands over the levels of the warnings in it, and so the words over theirs.
                Box(
                    Modifier.width(if (strip) levelWidth() else SIGN),
                    contentAlignment = Alignment.Center,
                ) { WebIcon(icon, tint = signInk(look)) }
                Column(Modifier.weight(1f).animateContentSize(Motion.pane())) {
                    val style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.5.sp, lineHeight = 20.sp)
                    WordsText(
                        title,
                        if (strip) style.copy(fontWeight = FontWeight.Bold) else style,
                        Modifier.semantics { heading() },
                        textAlign = TextAlign.Start,
                    )
                    if (!line.isNullOrEmpty()) {
                        Text(
                            line,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 17.sp),
                            color = if (strip) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (!plain) {
                    val turned by animateFloatAsState(if (open) 180f else 0f, Motion.pane(), label = "the row's chevron")
                    WebIcon(
                        R.drawable.ic_web_chevron_down,
                        Modifier.rotate(turned),
                        tint = if (strip) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        size = 18.dp,
                    )
                }
            }
            trailing?.invoke()
        }
        MotionPane(
            open,
            enter = expandVertically(Motion.pane(), expandFrom = Alignment.Top) + Motion.fade(),
            exit = shrinkVertically(Motion.pane(), shrinkTowards = Alignment.Top) + Motion.fadeAway(),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .animateContentSize(Motion.pane())
                    .then(
                        // What a row holds stands in line with its words.
                        if (strip) {
                            Modifier.padding(start = StripInset, end = StripInset, bottom = 6.dp)
                        } else {
                            Modifier.padding(start = SIGN + 12.dp, bottom = 14.dp)
                        },
                    ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = body,
            )
        }
    }
}

/** A press opens and closes it, and a screen reader hears which of the two it is. */
private fun Modifier.turns(
    open: Boolean,
    turn: () -> Unit,
) = clickable(role = Role.Button, onClick = turn).semantics {
    val done = {
        turn()
        true
    }
    if (open) collapse(action = done) else expand(action = done)
}

/** A strip's ground: a breath of its colour, and an edge of it in front. */
@Composable
private fun ground(look: FoldLook): Modifier {
    if (look == FoldLook.ROW) return Modifier
    val edge = if (look == FoldLook.WARNING) WarningColors.of(ORANGE) else MaterialTheme.colorScheme.outline
    val under = if (look == FoldLook.WARNING) edge.copy(alpha = 0.15f) else MaterialTheme.colorScheme.surfaceVariant
    return Modifier.drawBehind {
        drawRect(under)
        drawRect(edge, Offset.Zero, Size(4.dp.toPx(), size.height))
    }
}

/** On the strip's own ground the plain orange is too weak to read. */
@Composable
private fun signInk(look: FoldLook): Color =
    when (look) {
        FoldLook.ROW -> MaterialTheme.colorScheme.secondary
        FoldLook.WARNING -> lerp(MaterialTheme.colorScheme.onSurface, WarningColors.of(ORANGE), 0.65f)
        FoldLook.QUIET -> MaterialTheme.colorScheme.onSurfaceVariant
    }

/** As wide as the disc with a warning's level ([no.turlink.app.ui.warnings.Badge]), which grows a little with the text. */
@Composable
private fun levelWidth(): Dp = 32.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.25f)

private val SIGN = 20.dp
private val StripInset = 12.dp

/** The level the warnings' orange is of. */
private const val ORANGE = 3
