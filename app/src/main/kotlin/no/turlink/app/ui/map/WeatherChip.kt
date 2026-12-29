package no.turlink.app.ui.map

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.MotionPane
import no.turlink.app.ui.theme.figures
import no.turlink.app.ui.theme.tabular
import no.turlink.app.ui.warnings.SignSaid
import no.turlink.app.ui.warnings.WarningSign
import no.turlink.app.ui.warnings.sentences

internal val ChipCorner = 12.dp
private val ChipShape = RoundedCornerShape(ChipCorner)

/** Between the parts of the chip. */
private val GAP = 7.dp

/**
 * What the chip holds: the weather where the map looks ([card], R46), the danger warnings' [sign] (R52), or both. A warning is
 * heard first.
 */
internal data class ChipShown(
    val card: ChipSaid?,
    val sign: SignSaid?,
) {
    val said: String get() = sentences(listOfNotNull(sign?.said, card?.said))
}

/**
 * The weather where the map looks (`map-weather`, R46), top left over the map: the symbol of MET's code, whole degrees, the
 * rain when it rains, or in its place the radar's word on when rain starts or stops, and when an old forecast was fetched. A
 * button whose name says it all in words; a press opens the forecast panel. With large text it goes to a second line.
 *
 * With warnings where the map looks their sign is at its end and their words first in its name (R52). Where the weather is
 * silent the sign stands alone, 44 dp each way with a finger's 48, and a press opens the warning itself: what a press does is
 * the caller's.
 *
 * With [grow] the forecast panel grows out of it and back into it (R43): the chip says where it and its parts are, and draws
 * nothing while the panel is its ground.
 */
@Composable
internal fun WeatherChip(
    shown: ChipShown,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    grow: WeatherGrow? = null,
) {
    Pane(modifier.then(if (grow != null) Modifier.asGroundOf(grow) else Modifier), shape = ChipShape) {
        // One node for TalkBack: the button, its tag and its name. What is written in it says nothing of its own.
        Box(
            Modifier
                .testTag("map-weather")
                .clip(ChipShape)
                .clickable(role = Role.Button, onClick = onOpen)
                .semantics { contentDescription = shown.said },
        ) {
            ChipFace(shown, grow)
        }
    }
}

/**
 * What is written on the chip, which its button's name says for it. With no [grow] to tell it is drawn inside the forecast panel
 * while the chip's words fade ([ChipWords]), and then without the symbol and the degrees: the panel's own are on their way.
 */
@Composable
internal fun ChipFace(
    shown: ChipShown,
    grow: WeatherGrow? = null,
    travelled: Boolean = true,
) {
    Row(
        Modifier
            .heightIn(min = 44.dp)
            .widthIn(min = 44.dp)
            .padding(end = if (shown.card != null) 12.dp else 0.dp)
            .clearAndSetSemantics {},
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The weather comes and goes beside a sign that stays.
        AnimatedContent(
            targetState = shown.card,
            modifier = Modifier.weight(1f, fill = false),
            transitionSpec = {
                fadeIn(Motion.pane()) togetherWith fadeOut(Motion.pane()) using SizeTransform { _, _ -> Motion.pane() }
            },
            contentKey = { it != null },
            label = "the weather on the chip",
        ) { card -> if (card != null) Weather(card, grow, travelled) }
        MotionPane(shown.sign, Motion.growIn(), Motion.shrinkAway()) { sign ->
            WarningSign(sign.level, Modifier.padding(start = if (shown.card != null) GAP else 0.dp), sign.count)
        }
    }
}

/** The weather's own words on the chip. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Weather(
    said: ChipSaid,
    grow: WeatherGrow?,
    travelled: Boolean,
) {
    // The two that travel into the panel say where they are, or are not drawn where the panel's own are.
    fun Modifier.travels(part: Travels) =
        when {
            !travelled -> alpha(0f)
            grow != null -> onGloballyPositioned { grow.partAt(part, it) }
            else -> this
        }
    // Each part brings the room before it, so that a place with nothing in it takes none.
    FlowRow(
        Modifier.padding(start = 8.dp),
        verticalArrangement = Arrangement.Center,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        val style = MaterialTheme.typography.bodyMedium.figures()
        val small = style.copy(fontWeight = FontWeight.Bold, fontSize = 13.sp, lineHeight = 16.sp)
        WeatherSymbol(said.sym, 28.dp, Modifier.travels(Travels.SYMBOL))
        Text(
            tabular(said.degrees),
            Modifier.padding(start = GAP).travels(Travels.DEGREES),
            style = style.copy(fontWeight = FontWeight.Bold, fontSize = 17.sp),
        )
        // The mm and the radar's sentence trade places; a sentence that counts down is only read anew.
        AnimatedContent(
            targetState = said.next to said.rain,
            modifier = Modifier.weight(1f, fill = false),
            transitionSpec = {
                // What comes waits until what goes has gone.
                fadeIn(Motion.small(Motion.SMALL_MS)) togetherWith fadeOut(Motion.small()) using
                    SizeTransform { _, _ -> Motion.pane() }
            },
            contentKey = { (next, rain) ->
                if (next != null) {
                    1
                } else if (rain != null) {
                    2
                } else {
                    0
                }
            },
            label = "the rain on the chip",
        ) { (next, rain) ->
            (next ?: rain)?.let { Text(tabular(it), Modifier.padding(start = GAP), style = small) }
        }
        said.since?.let {
            Text(
                tabular(it),
                Modifier.padding(start = GAP),
                style = style.copy(fontSize = 13.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
