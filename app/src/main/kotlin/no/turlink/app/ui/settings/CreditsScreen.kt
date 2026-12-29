package no.turlink.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.ui.account.AccountHeading
import no.turlink.app.ui.account.AccountShape
import no.turlink.app.ui.theme.wordsAtStart

/**
 * The credits and licences (`map-credits`): the map's sources, the fonts and icons and the libraries, each with its
 * licence and the link to read it. A link opens in the browser, on the person's own tap: the app
 * itself calls no host but TurLink's.
 */
@Composable
internal fun CreditsContent() {
    val browser = LocalUriHandler.current

    Column(verticalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.testTag("map-credits")) {
        AccountHeading(
            title = stringResource(R.string.settings_credits_title),
            intro = stringResource(R.string.settings_credits_intro),
            tag = "map-credits-title",
        )
        CreditKind.entries.forEach { kind ->
            Text(
                text =
                    stringResource(
                        when (kind) {
                            CreditKind.MapData -> R.string.settings_credits_map
                            CreditKind.Design -> R.string.settings_credits_design
                            CreditKind.Library -> R.string.settings_credits_libraries
                        },
                    ),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Credits.all.filter { it.kind == kind }.forEach { credit -> CreditCard(credit, browser) }
        }
    }
}

/** One credit: its name, licence, what it is used for, the attribution it asks for, and the link to its licence. */
@Composable
private fun CreditCard(
    credit: Credit,
    browser: UriHandler,
) {
    Card(
        shape = AccountShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(text = credit.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text(
                text = stringResource(R.string.settings_credits_licence, stringResource(credit.licence)),
                style = MaterialTheme.typography.bodyMedium,
            )
            credit.usage?.let { Text(text = stringResource(it), style = MaterialTheme.typography.bodyMedium) }
            credit.attribution?.let {
                Text(text = it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = { browser.open(credit.url) }, modifier = Modifier.wordsAtStart()) {
                Text(stringResource(R.string.settings_credits_read))
            }
        }
    }
}

/** Opens [url] in the browser. A device without a browser has nothing to open it with. */
private fun UriHandler.open(url: String) {
    try {
        openUri(url)
    } catch (_: IllegalArgumentException) {
        // No app answers the link; the screen stays as it is.
    }
}
