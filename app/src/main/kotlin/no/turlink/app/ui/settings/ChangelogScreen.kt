package no.turlink.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.i18n.AppLocale
import no.turlink.app.ui.account.AccountHeading
import no.turlink.app.ui.theme.FramedButton

/** The settings frame supplies Back and scrolling. Leaving the page cancels its only request. */
@Composable
internal fun ChangelogContent(
    language: AppLocale,
    load: suspend (AppLocale) -> List<Release>? = ::publicReleases,
) {
    var loading by remember(language) { mutableStateOf(true) }
    var history by remember(language) { mutableStateOf<List<Release>?>(null) }
    if (loading) {
        LaunchedEffect(language) {
            history = load(language)
            loading = false
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.testTag("map-changelog")) {
        AccountHeading(title = stringResource(R.string.changelog_title), tag = "map-changelog-title")
        val entries = history
        when {
            loading -> Text(stringResource(R.string.changelog_loading))
            entries == null -> {
                Text(stringResource(R.string.changelog_failed))
                FramedButton(onClick = { loading = true }, modifier = Modifier.testTag("map-changelog-retry")) {
                    Text(stringResource(R.string.account_retry))
                }
            }
            entries.isEmpty() -> Text(stringResource(R.string.changelog_empty))
            else ->
                entries.forEach { release ->
                    HorizontalDivider()
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("${release.platform} · ${release.version}", style = MaterialTheme.typography.titleMedium)
                        Text(release.date, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        release.notes.forEach { note ->
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("•", Modifier.clearAndSetSemantics {})
                                Text(note)
                            }
                        }
                    }
                }
        }
    }
}
