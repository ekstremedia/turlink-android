package no.turlink.app.ui.map

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.i18n.AppLocale
import no.turlink.app.map.Badge
import no.turlink.app.ui.theme.LocalLook
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.MotionPane
import no.turlink.app.ui.theme.WebIcon

/** What the menu shows: who is looking (R7), the language the app speaks and whether it is drawn dark. */
data class MenuState(
    val signedIn: Boolean,
    val language: AppLocale,
    val dark: Boolean,
    /** The friend requests waiting, where Friends has no button on the screen: on a phone that follows a route (R27). Else null. */
    val friends: Int? = null,
    /** Find routes is not one press away: its place in the bar has the route that is followed. */
    val find: Boolean = false,
)

/** What the menu's rows do. */
internal class MenuActions(
    val onProfile: () -> Unit,
    val onLogin: () -> Unit,
    val onSettings: () -> Unit,
    val onGpx: () -> Unit,
    val onAbout: () -> Unit,
    val onLogout: () -> Unit,
    val onLanguage: (AppLocale) -> Unit,
    val onTheme: () -> Unit,
    val onFind: () -> Unit = {},
    val onFriends: () -> Unit = {},
    val onStats: () -> Unit = {},
    val onContributions: () -> Unit = {},
)

private val MenuWidth = 244.dp
private val RowShape = RoundedCornerShape(8.dp)

/**
 * The menu (`map-menu-dialog`), the web's small pane under its button: it grows out of the button, the map is not dimmed, and a press
 * outside it closes it. What is one press away already has no row (Find routes is in the bar, Friends in the header), and what is not
 * just now has one ([MenuState.find], [MenuState.friends]).
 */
@Composable
internal fun MapMenu(
    state: MenuState?,
    onClose: () -> Unit,
    actions: MenuActions,
    /** Where the header ends. */
    top: Dp,
) {
    Box(Modifier.fillMaxSize()) {
        // Not a MotionPane: a pane on its way out stops the fingers, and the whole map is under this one.
        if (state != null) {
            val quiet = remember { MutableInteractionSource() }
            Box(Modifier.fillMaxSize().clickable(quiet, indication = null, onClick = onClose))
        }
        val button = TransformOrigin(0.92f, 0f)
        MotionPane(
            state,
            Motion.growIn(button, Motion.pane()),
            Motion.shrinkAway(button, Motion.pane()),
            Modifier.align(Alignment.TopEnd).padding(top = top + 12.dp, end = 12.dp, bottom = 12.dp),
        ) { shown ->
            val title = stringResource(R.string.nav_menu)
            Pane(
                modifier =
                    Modifier
                        .width(MenuWidth)
                        // A press on the pane between its rows is not one outside it.
                        .clickable(enabled = false) {}
                        .semantics {
                            paneTitle = title
                            isTraversalGroup = true
                        }.testTag("map-menu-dialog"),
            ) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(8.dp)) {
                    if (shown.find) MenuRow(stringResource(R.string.nav_find), "map-find", R.drawable.ic_web_search, actions.onFind)
                    if (shown.friends != null) {
                        MenuRow(
                            stringResource(R.string.map_menu_friends),
                            "map-friends",
                            R.drawable.ic_web_users,
                            actions.onFriends,
                            shown.friends,
                        )
                    }
                    if (shown.signedIn) {
                        MenuRow(stringResource(R.string.nav_profile), "map-menu-profile", R.drawable.ic_web_user_round, actions.onProfile)
                        MenuRow(
                            stringResource(R.string.contribute_submissions),
                            "my-contributions",
                            R.drawable.ic_web_route,
                            actions.onContributions,
                        )
                        MenuRow(stringResource(R.string.nav_stats), "map-menu-stats", R.drawable.ic_web_chart_spline, actions.onStats)
                    } else {
                        MenuRow(
                            stringResource(R.string.account_login_title),
                            "map-menu-login",
                            R.drawable.ic_web_log_in,
                            actions.onLogin,
                        )
                    }
                    // The web's order; the tool itself is the site's, in the browser (decision 4).
                    MenuRow(stringResource(R.string.nav_gpx), "map-menu-gpx", R.drawable.ic_web_route, actions.onGpx)
                    MenuRow(
                        stringResource(R.string.map_menu_settings),
                        "map-menu-settings",
                        R.drawable.ic_web_sliders_horizontal,
                        actions.onSettings,
                    )
                    MenuRow(stringResource(R.string.nav_about), "map-menu-about", R.drawable.ic_web_info, actions.onAbout)
                    if (shown.signedIn) {
                        MenuRow(stringResource(R.string.map_menu_logout), "map-menu-logout", R.drawable.ic_web_log_out, actions.onLogout)
                    }
                    HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    LanguageAndTheme(shown, actions)
                }
            }
        }
    }
}

/** The web's menu row: its icon in the accent before the words. */
@Composable
private fun MenuRow(
    label: String,
    tag: String,
    @DrawableRes icon: Int,
    onClick: () -> Unit,
    /** What waits there. */
    count: Int = 0,
) {
    val counted = Badge.text(count)
    val spoken = if (counted != null) stringResource(R.string.map_menu_badge, count) else null
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RowShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { if (spoken != null) stateDescription = spoken }
            .padding(horizontal = 10.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        WebIcon(icon, tint = MaterialTheme.colorScheme.secondary)
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        if (counted != null) CountBadge(counted, "$tag-badge")
    }
}

/** The four languages by their codes (a flag would give Bokmål and Nynorsk the same picture) and the theme button. */
@Composable
private fun LanguageAndTheme(
    shown: MenuState,
    actions: MenuActions,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        AppLocale.entries.forEach { locale ->
            val on = locale == shown.language
            val name = stringResource(locale.labelRes)
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(RowShape)
                    .background(if (on) LocalLook.current.selected else Color.Transparent)
                    .clickable(role = Role.RadioButton) { actions.onLanguage(locale) }
                    .semantics {
                        contentDescription = name
                        selected = on
                    }.testTag("map-language-${locale.tag}"),
                contentAlignment = Alignment.Center,
            ) {
                // Two letters that fit at any text size the row can hold.
                WordsText(
                    locale.tag.uppercase(),
                    MaterialTheme.typography.labelLarge.copy(
                        fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                        color = if (on) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurface,
                    ),
                )
            }
        }
        val theme = stringResource(if (shown.dark) R.string.nav_theme_light else R.string.nav_theme_dark)
        Box(
            Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .clip(RowShape)
                .clickable(role = Role.Button, onClick = actions.onTheme)
                .semantics { contentDescription = theme }
                .testTag("map-theme"),
            contentAlignment = Alignment.Center,
        ) { WebIcon(if (shown.dark) R.drawable.ic_web_sun else R.drawable.ic_web_moon) }
    }
}
