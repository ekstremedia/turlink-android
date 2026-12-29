package no.turlink.app.ui.map

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.ui.warnings.AlongRow
import no.turlink.app.ui.warnings.AlongSaid
import no.turlink.app.ui.warnings.Body
import no.turlink.app.ui.warnings.Link
import no.turlink.app.ui.warnings.Quiet
import no.turlink.app.ui.warnings.SourceLink
import no.turlink.app.ui.warnings.Theirs
import no.turlink.app.ui.warnings.WarningRow
import no.turlink.app.ui.warnings.quietStyle

/*
 * The warnings along the previewed route (map-screen R52), in two places. What the line runs into is a strip over "Follow"; what else
 * there is to say has a row under it: that there are none, which never stands without that it does not mean safe, or what is not known,
 * and then never "none". Both only show what [AlongSaid] has worked out and worded.
 */

/** The strip (`route-warned`): the highest warning with its days and how many more there are, and opened a row for each, which opens it whole. */
@Composable
internal fun RouteWarned(
    said: AlongSaid,
    first: AlongRow,
    modifier: Modifier = Modifier,
    onOpen: (AlongRow) -> Unit,
) {
    val more = said.rows.size - 1
    val others = if (more > 0) stringResource(R.string.routes_preview_warned_more, "$more") else null
    RouteFold(
        icon = R.drawable.ic_web_triangle_alert,
        title = first.title,
        line = listOfNotNull(first.days.ifEmpty { null }, others).joinToString(" · "),
        tag = "route-warned",
        modifier = modifier,
        look = if (first.loud) FoldLook.WARNING else FoldLook.QUIET,
    ) {
        Column { said.rows.forEachIndexed { at, row -> Along(row, first = at == 0) { onOpen(row) } } }
        Quiet(stringResource(R.string.warnings_safe))
        Links(said.credits)
    }
}

/** The row (`route-warnings`): that there are none, or what cannot be told and where one can look instead. While it is on its way it opens nothing. */
@Composable
internal fun RouteWarnings(
    said: AlongSaid,
    modifier: Modifier = Modifier,
) {
    val none = said.none
    RouteFold(
        icon = R.drawable.ic_web_shield,
        title = stringResource(if (none != null) R.string.routes_preview_no_warnings else R.string.warnings_route_title),
        line = if (none != null) stringResource(R.string.routes_preview_not_safe) else said.notes.joinToString(" ") { it.text },
        tag = "route-warnings",
        modifier = modifier,
        plain = said.coming,
    ) {
        Quiet(none ?: stringResource(R.string.warnings_safe))
        Links(said.sites)
    }
}

/** All that is said of the warnings, for a screen reader to be told once when it is known. */
@Composable
internal fun spokenOf(said: AlongSaid): String =
    if (said.none != null) {
        "${stringResource(R.string.routes_preview_no_warnings)}. ${stringResource(R.string.routes_preview_not_safe)}."
    } else {
        (said.rows.map { "${it.title}, ${it.days}." } + said.notes.map { it.text }).joinToString(" ")
    }

@Composable
private fun Links(links: List<SourceLink>) {
    if (links.isEmpty()) return
    val browser = LocalUriHandler.current
    Column { links.forEach { link -> Link(link.name, { runCatching { browser.openUri(link.address) } }) } }
}

@Composable
private fun Along(
    row: AlongRow,
    first: Boolean,
    onOpen: () -> Unit,
) {
    // The level is in the title's words too.
    val sign = if (row.level > 0) "${row.level}" else "?"
    // The signs stand in line with the strip's own.
    WarningRow(row.level.takeIf { it > 0 }, sign, "route-warning", first, onOpen, side = 0.dp) {
        Body(row.title, weight = FontWeight.Bold)
        if (row.place.isNotEmpty()) {
            Theirs(row.place, row.language, style = quietStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Quiet(row.days)
    }
}
