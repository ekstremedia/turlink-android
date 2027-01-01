package no.turlink.app.ui.map

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Badge
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.coerceAtMost
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import no.turlink.app.R
import no.turlink.app.ui.theme.Leaving
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.MotionPane
import no.turlink.app.ui.theme.WebIcon

/**
 * How high the finder is on a screen of [screenHeight]: always the same, whatever it shows, so that the map over it (which the list
 * follows) is not another one each time the list is longer or shorter. A low screen gives it a larger part.
 */
internal fun finderHeight(screenHeight: Dp): Dp =
    (screenHeight * FINDER_SHARE).coerceAtLeast(FINDER_LEAST).coerceAtMost((screenHeight - MAP_LEAST).coerceAtLeast(0.dp))

private const val FINDER_SHARE = 0.57f
private val FINDER_LEAST = 300.dp

/** What is always left of the map over it. */
private val MAP_LEAST = 110.dp

/** The star of what is previewed: whether it is a favourite, and the press that turns that. */
internal class PaneStar(
    val on: Boolean,
    val onPress: () -> Unit,
)

/**
 * The way back, in the tabs' place while one has stepped into something: [word] says where a press goes ("Alle ruter"), and [spoken] what it
 * does. [depth] is how many steps in one is.
 */
internal class PaneHead(
    val depth: Int,
    val word: String,
    val spoken: String,
    val tag: String,
    val onBack: () -> Unit,
)

/**
 * The finder (`map-finder`) shows public routes, trips or favourites. [sharedTrips] is how
 * many trips have been shared with the person that they have not seen.
 */
@Composable
internal fun FinderPane(
    tab: FinderTab,
    sharedTrips: Int,
    height: Dp,
    onTab: (FinderTab) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    /** Null while no preview is answered, or it is not known whether what is previewed is a favourite (R51). */
    star: PaneStar? = null,
    /** Null over a view's own list, which has the two views' tabs there. */
    head: PaneHead? = null,
    detail: DetailHead? = null,
    rowFocus: RouteRowFocus? = null,
    /** What its ground has round it ([toTheEdges]); [height] is without it. */
    around: PaddingValues = NothingAround,
    level: FinderLevel? = null,
    drag: SheetDrag = remember { SheetDrag() },
    summary: String = "",
    resize: (FinderLevel) -> Unit = {},
    public: @Composable () -> Unit,
    mine: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val steps = remember { OneStep(scope) }
    Pane(
        modifier = modifier.fillMaxWidth().height(height + around.calculateBottomPadding()).testTag("map-finder"),
        shape = SheetShape,
        around = around,
    ) {
        Column(Modifier.padding(horizontal = SheetInset)) {
            if (level != null) {
                FinderHandle(level, summary, resize, onClose, drag)
                if (level == FinderLevel.SMALL && height <= 48.dp) return@Column
            }
            if (detail != null) {
                detail.Handle()
                val titleOnly = detail.resize != null && height <= TitleHeight
                if (head != null && !titleOnly) BackTo(head) { steps.back(head.onBack) }
                RouteCardHead(
                    name = detail.name,
                    // A partially scrolled row must not clip the heading's accessibility bounds.
                    modifier = Modifier.zIndex(1f),
                    onOpen = detail.expand,
                    singleLine = true,
                    onClose = { steps.press(onClose) },
                    star = star?.let { { Star(it) } },
                )
                if (titleOnly) return@Column
            } else {
                val line by animateFloatAsState(if (head != null) 1f else 0f, Motion.pane(), label = "the line under the head")
                val ink = MaterialTheme.colorScheme.outlineVariant
                Row(
                    Modifier
                        .fillMaxWidth()
                        .drawBehind {
                            // From edge to edge of the panel, for what is under it scrolls beneath it.
                            val out = SheetInset.toPx()
                            val y = size.height - 0.5.dp.toPx()
                            drawLine(ink, Offset(-out, y), Offset(size.width + out, y), 1.dp.toPx(), alpha = line)
                        }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AnimatedContent(
                        targetState = head,
                        modifier = Modifier.weight(1f),
                        contentKey = { it?.run { depth to word } },
                        transitionSpec = {
                            stepping((targetState?.depth ?: 0) - (initialState?.depth ?: 0)) using
                                SizeTransform(clip = false) { _, _ -> Motion.pane() }
                        },
                        contentAlignment = Alignment.CenterStart,
                        label = "the finder's head",
                    ) { shown ->
                        Leaving(shown?.depth != head?.depth || shown?.word != head?.word) {
                            if (shown != null) {
                                BackTo(shown) { steps.back(shown.onBack) }
                            } else {
                                Tabs(tab, sharedTrips) { steps.press { onTab(it) } }
                            }
                        }
                    }
                    MotionPane(
                        star,
                        Motion.fade() + expandHorizontally(Motion.pane()),
                        Motion.fadeAway() + shrinkHorizontally(Motion.pane()),
                    ) { Star(it) }
                    CloseCross(stringResource(R.string.nav_close), "map-finder-close", { steps.press(onClose) }, CrossAtEdge)
                }
            }
            AnimatedContent(
                targetState = tab,
                modifier = Modifier.fillMaxSize(),
                transitionSpec = { Motion.fade() togetherWith Motion.fadeAway() },
                label = "the finder's view",
            ) { shown ->
                Leaving(shown != tab, Modifier.fillMaxSize()) {
                    CompositionLocalProvider(LocalRouteRowFocus provides rowFocus.takeIf { detail == null }) {
                        if (shown == FinderTab.PUBLIC) public() else mine()
                    }
                }
            }
        }
    }
}

@Composable
private fun Tabs(
    tab: FinderTab,
    sharedTrips: Int,
    onTab: (FinderTab) -> Unit,
) {
    FlowRow(Modifier.fillMaxWidth().selectableGroup().testTag("route-tabs"), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        Tab(R.string.map_finder_tab_public, "route-tab-public", tab == FinderTab.PUBLIC, 0, Modifier) { onTab(FinderTab.PUBLIC) }
        Tab(R.string.map_finder_tab_mine, "route-tab-mine", tab == FinderTab.MINE, sharedTrips, Modifier) { onTab(FinderTab.MINE) }
        Tab(R.string.routes_favourite_heading, "route-tab-favourites", tab == FinderTab.FAVOURITES, 0, Modifier) {
            onTab(FinderTab.FAVOURITES)
        }
    }
}

/** An arrow and where it goes, the whole of it one target. The arrow's own edge is in line with what is under it. */
@Composable
private fun BackTo(
    head: PaneHead,
    onBack: () -> Unit,
) {
    Row(
        Modifier
            .offset(x = -ARROW_ROOM)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClickLabel = head.spoken, role = Role.Button, onClick = onBack)
            .testTag(head.tag)
            .heightIn(min = 48.dp)
            .padding(end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        WebIcon(R.drawable.ic_web_chevron_right, Modifier.rotate(180f), size = 22.dp)
        WordsText(head.word, MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Bold), textAlign = TextAlign.Start)
    }
}

/**
 * A double press on Back takes one step (the contract's "A double press"): for a moment after it the head takes no press, for what comes in
 * its place lies under the same finger, and a phone may count each tap as a first one.
 */
private class OneStep(
    private val scope: CoroutineScope,
) {
    private var resting = false

    fun press(act: () -> Unit) {
        if (!resting) act()
    }

    fun back(step: () -> Unit) =
        press {
            resting = true
            step()
            scope.launch {
                delay(DOUBLE_PRESS_MS)
                resting = false
            }
        }
}

private const val DOUBLE_PRESS_MS = 400L

/** What the drawing of an arrow has empty before it. */
private val ARROW_ROOM = 7.dp

/** `route-favourite`, beside the ✕: filled where it is a favourite, and a screen reader hears what a press does. */
@Composable
internal fun Star(star: PaneStar) {
    val label = stringResource(if (star.on) R.string.routes_favourite_remove else R.string.routes_favourite_add)
    val colour = LocalContentColor.current
    IconToggleButton(
        checked = star.on,
        onCheckedChange = { star.onPress() },
        modifier = Modifier.size(48.dp).testTag("route-favourite").semantics { contentDescription = label },
        colors = IconButtonDefaults.iconToggleButtonColors(contentColor = colour, checkedContentColor = colour),
    ) {
        Crossfade(star.on, animationSpec = Motion.small(), label = "the star") { on ->
            WebIcon(if (on) R.drawable.ic_web_star_filled else R.drawable.ic_web_star, size = 22.dp)
        }
    }
}

@Composable
private fun Tab(
    @androidx.annotation.StringRes text: Int,
    tag: String,
    chosen: Boolean,
    badge: Int,
    modifier: Modifier,
    onChoose: () -> Unit,
) {
    val colours = MaterialTheme.colorScheme
    Row(
        modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .selectable(selected = chosen, role = Role.Tab, onClick = onChoose)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val rule = colours.primary
        Text(
            stringResource(text),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = if (chosen) colours.primary else colours.onSurfaceVariant,
            modifier =
                Modifier
                    .drawBehind {
                        if (chosen) drawLine(rule, Offset(0f, size.height), Offset(size.width, size.height), 2.dp.toPx())
                    }.padding(horizontal = 6.dp, vertical = 6.dp),
        )
        if (badge > 0) Badge(Modifier.padding(start = 4.dp).testTag("route-tab-badge")) { Text("$badge") }
    }
}
