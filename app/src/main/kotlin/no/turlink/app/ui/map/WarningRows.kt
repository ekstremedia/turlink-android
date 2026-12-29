package no.turlink.app.ui.map

import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.turlink.app.R
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.MotionPane
import no.turlink.app.ui.theme.WebIcon
import no.turlink.app.ui.theme.figures
import no.turlink.app.ui.warnings.HereSaid
import no.turlink.app.ui.warnings.Item
import no.turlink.app.ui.warnings.Link
import no.turlink.app.ui.warnings.NoteSaid
import no.turlink.app.ui.warnings.RowSaid
import no.turlink.app.ui.warnings.WarningSign
import no.turlink.app.ui.warnings.largeText

/** Room at the end of every row for Yr and Close, which stand over the first, so that the chevrons line up. */
private val CLOSE_ROOM = 100.dp

private val RowHeight = 54.dp

/**
 * The danger warnings at the top of the forecast panel (`map-weather-warnings`, map-screen R52): what cannot be told, and under
 * it a row for each warning at the place looked at, most serious first. It is there only with something to say, and comes and
 * goes with the app's motion. A row opens its warning.
 */
@Composable
internal fun WarningRows(
    said: HereSaid?,
    onOpen: (Item) -> Unit,
    openLink: (String) -> Unit,
) {
    MotionPane(
        said?.takeIf { it.rows.isNotEmpty() || it.notes.isNotEmpty() },
        enter = expandVertically(Motion.pane(), expandFrom = Alignment.Top) + fadeIn(Motion.pane()),
        exit = shrinkVertically(Motion.pane(), shrinkTowards = Alignment.Top) + fadeOut(Motion.pane()),
    ) { here ->
        Column(Modifier.fillMaxWidth().testTag("map-weather-warnings")) {
            here.notes.forEach { note -> Note(note, openLink) }
            here.rows.forEachIndexed { i, row ->
                if (i > 0 || here.notes.isNotEmpty()) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Warning(row) { onOpen(row.item) }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

@Composable
private fun Note(
    note: NoteSaid,
    openLink: (String) -> Unit,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = RowHeight)
            .padding(start = 16.dp, end = CLOSE_ROOM, top = 7.dp, bottom = 7.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        contentAlignment = Alignment.CenterStart,
    ) {
        LinkedNote(note, MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 19.sp), openLink)
    }
}

/**
 * The note's words, and beside them the way to its source, as high as a finger needs. With large text it stands under them, where
 * it has room.
 */
@Composable
private fun LinkedNote(
    note: NoteSaid,
    style: TextStyle,
    openLink: (String) -> Unit,
) {
    val link = note.link
    if (link == null) {
        Text(note.text, style = style)
        return
    }
    val way: @Composable () -> Unit = { Link(link.name, { openLink(link.address) }) }
    if (largeText()) {
        Column {
            Text(note.text, style = style)
            way()
        }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(note.text, Modifier.weight(1f, fill = false), style = style)
            way()
        }
    }
}

@Composable
private fun Warning(
    row: RowSaid,
    onOpen: () -> Unit,
) {
    val style = MaterialTheme.typography.bodyMedium.figures()
    val under =
        buildAnnotatedString {
            row.area?.let { area ->
                // Marked as the source's own language, so that TalkBack reads it in it.
                withStyle(SpanStyle(localeList = LocaleList(area.language.wire))) { append(area.text) }
                if (row.place.isNotEmpty()) append(" · ")
            }
            append(row.place)
        }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onOpen)
            .testTag("map-weather-warning")
            .heightIn(min = RowHeight)
            .padding(start = 16.dp, end = CLOSE_ROOM, top = 7.dp, bottom = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The level is in the title's words too.
        WarningSign(row.level)
        Column(Modifier.weight(1f)) {
            Text(row.title, style = style.copy(fontWeight = FontWeight.Bold, fontSize = 15.sp, lineHeight = 19.sp))
            Text(
                under,
                style = style.copy(fontSize = 13.sp, lineHeight = 19.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        WebIcon(R.drawable.ic_web_chevron_right, size = 17.dp, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
