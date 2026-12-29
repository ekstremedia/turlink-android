package no.turlink.app.ui.map

import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import no.turlink.app.ui.theme.Motion
import kotlin.math.roundToInt

/*
 * Who gets how much of the map screen. Worked out here and not in `MapPaneLayer`, which has the panes themselves.
 */

/**
 * The header and the bar: each slides on one transition with the room it takes, so that what stands against them never lags a frame. Both
 * are measured, since large text and the walk's numbers on a line of their own make them higher.
 */
internal class MapBars(
    val header: Transition<Boolean>,
    val bar: Transition<Boolean>,
    private val headerPx: MutableIntState,
    private val barPx: MutableIntState,
    /** What the header takes from the top of the screen, and the bar from its foot, with the phone's own insets. */
    val top: Dp,
    val bottom: Dp,
    /** What the bar has of [bottom] besides the phone's own inset: it goes when the bar does. */
    val ofBar: Dp,
    /** What the bar leaves bare of the phone's own inset as it goes, which a sheet's ground then fills. */
    val bare: Dp,
) {
    fun headerIs(px: Int) {
        headerPx.intValue = px
    }

    fun barIs(px: Int) {
        barPx.intValue = px
    }
}

/** [headerLeast] and [barLeast] are how high the two are before they have been measured, without the phone's own insets. */
@Composable
internal fun rememberMapBars(
    header: Boolean,
    bar: Boolean,
    headerLeast: Dp,
    barLeast: Dp,
    still: WindowInsets,
): MapBars {
    val density = LocalDensity.current
    val status = still.getTop(density)
    val nav = still.getBottom(density)
    val headerPx = remember { mutableIntStateOf(0) }
    val barPx = remember { mutableIntStateOf(0) }
    val headerOut = updateTransition(header, label = "the header")
    val barOut = updateTransition(bar, label = "the bar")
    val headerShare by headerOut.animateFloat({ Motion.pane() }, label = "under the header") { if (it) 1f else 0f }
    val barShare by barOut.animateFloat({ Motion.pane() }, label = "over the bar") { if (it) 1f else 0f }
    val headerMost = maxOf(headerPx.intValue, status + with(density) { headerLeast.roundToPx() })
    val barMost = maxOf(barPx.intValue, nav + with(density) { barLeast.roundToPx() })
    // Their own heights change too.
    val headerHigh by animateIntAsState(headerMost, Motion.pane(), label = "how high the header is")
    val barHigh by animateIntAsState(barMost, Motion.pane(), label = "how high the bar is")
    return with(density) {
        val bottom = (nav + ((barHigh - nav) * barShare).roundToInt()).toDp()
        MapBars(
            headerOut,
            barOut,
            headerPx,
            barPx,
            top = (status + ((headerHigh - status) * headerShare).roundToInt()).toDp(),
            bottom = bottom,
            ofBar = bottom - nav.toDp(),
            bare = (nav * (1 - barShare)).roundToInt().toDp(),
        )
    }
}

/** What stands on the map and takes of its height, each 0 while it is not there. */
internal data class OnMap(
    /** The review's card at the top. */
    val card: Dp,
    /** With the menu's button over them, where that stands alone. */
    val tools: Dp,
    /** The scale and the credits, at the foot. */
    val credits: Dp,
    /** The radar's strip over them, with the gap between the two (R54). */
    val strip: Dp,
    /** The sheet of a followed route's bar, over the bar on a phone. */
    val pair: Dp,
)

/**
 * Divide the free space in [area] between bottom panels without overlap. Each gets at least [FOOT_LEAST]
 * and scrolls internally when its content is taller.
 */
internal class FootRoom(
    /** The map between the header and the bar. */
    val area: Dp,
    standing: OnMap,
    /** How high the whole screen is, and whether that is low. */
    private val screen: Dp,
    low: Boolean,
    /** On a low and wide screen the foot panes stand beside the card and the tools, not under them. */
    beside: Boolean,
    /** What the bar gives the map as it leaves under the forecast's sheet; 0 where it stays. */
    leaving: Dp,
) {
    private val tools = standing.tools
    private val credits = standing.credits
    private val overCredits = credits + standing.strip

    /** The map as it is once the bar is out from under a sheet, which [area] has not yet while the bar leaves. */
    private val out = area + leaving

    /** For a pane at the foot, which is as wide as the map: under the card and the tools at the top. */
    val foot: Dp
    val list: Dp = (area - maxOf(tools, overCredits) - FootGaps).coerceAtLeast(FOOT_LEAST)
    val finder: Dp = minOf(finderHeight(screen), list)

    /**
     * Whether the scale's line would lie on the tools over an open finder, which leaves the same strip whatever it shows: often one with room
     * for that line under the tools, and for that alone. [did] and [text]: see [meetsTools].
     */
    fun lineMeetsTools(
        text: Float,
        did: Boolean,
    ): Boolean {
        val finder = minOf(finderHeight(screen), out - maxOf(tools, overCredits) - FootGaps).coerceAtLeast(FOOT_LEAST)
        return out - tools - finder - FootMargin < credits + FootGaps + if (did) STAYS * text else 0.dp
    }

    /** For the sheet of a followed route's bar, under the tools. */
    val pairSheet: Dp

    /**
     * For the forecast's sheet, which leaves the map high enough for the tools, and a strip on a low phone on its side. Of the map
     * as it is once the bar is out under it: [area] still has the bar while it leaves, and the height the sheet opens with is the one it keeps.
     */
    val forecast: Dp

    private val pane = (area - PaneInset * 2 - overCredits - StackGap).coerceAtLeast(FOOT_LEAST)

    /** For a pane at the top of a wide screen, the forecast's or a followed route's, over a foot whose upper edge is at [footTop]. */
    fun paneOver(footTop: Dp): Dp = minOf(pane, footTop - PaneInset - StackGap).coerceAtLeast(PANE_LEAST)

    init {
        val above = if (beside) 0.dp else maxOf(standing.card, tools)
        foot = (area - above - overCredits - FootGaps - standing.pair).coerceAtLeast(FOOT_LEAST)
        val kept = if (low) SHEET_STRIP else maxOf(TOOLS_ROOM, tools + 20.dp, overCredits + 20.dp)
        forecast = (out - kept - FootMargin).coerceAtLeast(FOOT_LEAST)
        val overPair = if (low) overCredits + 20.dp else maxOf(tools, overCredits) + 20.dp
        pairSheet = (area - overPair).coerceAtLeast(FOOT_LEAST)
    }

    /**
     * Whether what stands at the foot could reach up to the tools, had it the whole width: the credits with their box open, the radar's strip
     * and a note. There is always room for one note, so that nothing moves aside when it comes. [text] is how large the text is. What it [did]
     * the last time counts: ending short of them makes the foot higher, since its words wrap, and at the limit it would else go to and fro for ever.
     */
    fun meetsTools(
        text: Float,
        did: Boolean,
    ): Boolean {
        val foot = maxOf(ROOM_UNDER_TOOLS * text, overCredits + StackGap + FootGaps + NOTE_ROOM * text)
        return area - tools < foot + if (did) STAYS * text else 0.dp
    }

    /** What the layers panel leaves at the foot, so that it ends over the scale and the credits: less where an open box would leave it nothing. */
    fun underLayers(top: Dp): Dp =
        (credits + StackGap).coerceAtMost((area - top - FootMargin - FOOT_LEAST).coerceAtLeast(0.dp)) + FootMargin
}

/** What is kept between the foot of the map and the last thing in the stack there, the web's inset. */
internal val FootMargin = 10.dp

/** The room between the card, the foot pane, the credits and the edges. */
internal val FootGaps = 32.dp

/** What a foot pane gets however little is left, and scrolls in. */
internal val FOOT_LEAST = 120.dp

/** The same for a pane at the top while a note stands at the foot of a low screen, with large text. */
internal val PANE_LEAST = 96.dp

/** The inset of the weather's chip and pane from the top and the left of the map (R46). */
internal val PaneInset = 12.dp

/** What the forecast's sheet leaves of a phone's map for the tools, at least, and on a low phone on its side. */
private val TOOLS_ROOM = 158.dp

/** Under this much room below the tools, what stands at the foot ends short of them. At text of its own size: larger needs more. */
private val ROOM_UNDER_TOOLS = 260.dp

/** A note of two lines at the foot, with the gap to what is under it. */
private val NOTE_ROOM = 76.dp

/** So much more room must there be before the foot has the whole width again: more than the lines that its words wrap to. */
private val STAYS = 48.dp
private val SHEET_STRIP = 60.dp
