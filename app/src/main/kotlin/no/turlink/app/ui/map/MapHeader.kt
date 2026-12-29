package no.turlink.app.ui.map

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import no.turlink.app.R
import no.turlink.app.map.Badge
import no.turlink.app.map.LocateMode
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.ui.theme.BrandMark
import no.turlink.app.ui.theme.ButtonShape
import no.turlink.app.ui.theme.LocalLook
import no.turlink.app.ui.theme.WebIcon
import no.turlink.app.ui.theme.tabular

/** Under this width the brand is its mark alone, as on the web. */
private const val MARK_ALONE_UNDER_DP = 350

/** From this width the position button says "My position" too. */
private const val PLACE_WORDS_FROM_DP = 1100

/** What the position button says: how the map follows, and how exact the position is (null without one). */
internal data class PositionShown(
    val locate: LocateMode,
    val accuracyM: Double?,
)

/** "± 12 m", from a kilometre in kilometres; "GPS" without a position, or while the position is not asked to be shown (R17). */
@Composable
private fun accuracyText(
    shown: PositionShown,
    languageTag: String,
): String {
    val metres = shown.accuracyM?.takeIf { shown.locate != LocateMode.OFF }
    return when {
        metres == null -> stringResource(R.string.map_place_gps)
        metres < 1000 -> stringResource(R.string.map_place_accuracy_short, metres.toInt())
        else -> {
            val written = NumbersFormat.listDistance(metres, NumbersFormat.style(languageTag))
            stringResource(R.string.map_place_accuracy_km, written)
        }
    }
}

/**
 * The top bar (`map-header`), the web's navbar: the brand, the person's position (`map-locate`), Friends for an account and the menu. From
 * 744 dp the bar of the actions stands in it too ([actions]).
 */
@Composable
internal fun MapHeader(
    widthDp: Int,
    languageTag: String,
    /** Null where the position has no button here: in a review. */
    position: PositionShown?,
    onLocate: () -> Unit,
    /** The friend requests waiting; null for a guest, who has no Friends. */
    friendRequests: Int?,
    onFriends: () -> Unit,
    onMenu: () -> Unit,
    /** The status bar's and the cutout's room. */
    insets: WindowInsets,
    modifier: Modifier = Modifier,
    /** How wide [actions] is; null on a phone, whose bar is under the map. */
    actions: Pair<Dp, @Composable () -> Unit>? = null,
) {
    Surface(modifier = modifier.fillMaxWidth().testTag("map-header"), color = MaterialTheme.colorScheme.surface, shadowElevation = 4.dp) {
        Row(
            Modifier
                .windowInsetsPadding(insets)
                .heightIn(min = if (widthDp >= WIDE_FROM_DP) 56.dp else 52.dp)
                .padding(start = 12.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Brand(widthDp < MARK_ALONE_UNDER_DP, Modifier.weight(1f))
            if (actions != null) {
                Box(Modifier.width(actions.first)) { actions.second() }
            }
            if (position != null) LocateButton(position, languageTag, widthDp >= PLACE_WORDS_FROM_DP, onLocate)
            if (friendRequests != null) {
                val counted = Badge.text(friendRequests)
                val spoken = if (counted != null) stringResource(R.string.map_menu_badge, friendRequests) else null
                Box {
                    HeaderButton(onFriends, stringResource(R.string.map_menu_friends), "map-friends", spoken) {
                        WebIcon(R.drawable.ic_web_users)
                    }
                    if (counted != null) CountBadge(counted, "map-friends-badge", Modifier.align(Alignment.TopEnd))
                }
            }
            HeaderButton(onMenu, stringResource(R.string.nav_open_menu), "map-menu") { WebIcon(R.drawable.ic_web_menu) }
        }
    }
}

/** The mark and the name (`map-brand`), the mark alone where the name does not fit on one line. A trip's page buttons take this place. */
@Composable
private fun Brand(
    markAlone: Boolean,
    modifier: Modifier = Modifier,
) {
    val name = stringResource(R.string.app_name)
    // The web's `.brand`: its own tighter tracking, in the ink beside the mark's amber.
    val style = MaterialTheme.typography.titleLarge.copy(letterSpacing = (-0.053).em)
    val measurer = rememberTextMeasurer()
    val mark = with(LocalDensity.current) { 34.dp.roundToPx() }
    BoxWithConstraints(modifier) {
        val words = !markAlone && measurer.measure(name, style).size.width + mark <= constraints.maxWidth
        Row(
            Modifier.semantics(mergeDescendants = true) { if (!words) contentDescription = name }.testTag("map-brand"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            BrandMark()
            if (words) Text(name, style = style, maxLines = 1, softWrap = false)
        }
    }
}

/** A 44 dp button of the header: its touch area is 48 dp. */
@Composable
private fun HeaderButton(
    onClick: () -> Unit,
    description: String,
    tag: String,
    state: String? = null,
    content: @Composable () -> Unit,
) {
    Box(
        Modifier
            .minimumInteractiveComponentSize()
            .size(ToolSize)
            .clip(ButtonShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = description
                if (state != null) stateDescription = state
            }.testTag(tag),
        contentAlignment = Alignment.Center,
    ) { content() }
}

/**
 * My position, as the web's navbar has it: following in the accent on the selected ground, released an outline with the same accuracy,
 * off an outline and "GPS". Turning with the person, which only the app does, shows the arrow they face by. It is 104 dp wide in every
 * state, so that nothing beside it moves.
 */
@Composable
private fun LocateButton(
    shown: PositionShown,
    languageTag: String,
    words: Boolean,
    onClick: () -> Unit,
) {
    val name = stringResource(R.string.map_locate_label)
    val state = locateState(shown.locate)
    val following = shown.locate == LocateMode.FOLLOW || shown.locate == LocateMode.FACING
    val accent = MaterialTheme.colorScheme.secondary
    val ink = if (following) accent else MaterialTheme.colorScheme.onSurface
    val accuracy = accuracyText(shown, languageTag)
    Box(Modifier.minimumInteractiveComponentSize(), contentAlignment = Alignment.Center) {
        Row(
            Modifier
                .widthIn(min = if (words) 200.dp else 104.dp)
                .heightIn(min = 40.dp)
                .clip(ButtonShape)
                .background(if (following) LocalLook.current.selected else Color.Transparent)
                .border(1.dp, if (following) Color.Transparent else MaterialTheme.colorScheme.outlineVariant, ButtonShape)
                .clickable(role = Role.Button, onClick = onClick)
                .semantics {
                    contentDescription = listOf(name, accuracy).joinToString(", ")
                    stateDescription = state
                }.testTag("map-locate")
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        ) {
            LocateIcon(shown.locate, ink)
            if (words) {
                Text(stringResource(R.string.map_place_position), style = MaterialTheme.typography.labelLarge, color = ink)
            }
            Text(
                tabular(accuracy),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = ink,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.testTag("map-accuracy"),
            )
        }
    }
}

/** How the position button says it stands, to a screen reader. */
@Composable
internal fun locateState(locate: LocateMode): String =
    stringResource(
        when (locate) {
            LocateMode.OFF -> R.string.map_state_off
            LocateMode.FOLLOW -> R.string.map_locate_follow
            LocateMode.FACING -> R.string.map_locate_facing
            LocateMode.RELEASED -> R.string.map_locate_released
        },
    )

/** The web's: a ring with a dot while the map follows; the arrow the person faces by while the map turns with them. */
@Composable
internal fun LocateIcon(
    locate: LocateMode,
    tint: Color,
) {
    when (locate) {
        LocateMode.FACING -> Glyph(Glyphs.Facing, tint = tint)
        LocateMode.FOLLOW -> WebIcon(R.drawable.ic_web_locate_fixed, tint = tint)
        LocateMode.RELEASED, LocateMode.OFF -> WebIcon(R.drawable.ic_web_locate, tint = tint)
    }
}
