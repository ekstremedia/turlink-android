package no.turlink.app.ui.map

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import no.turlink.app.R
import no.turlink.app.routes.RouteFinderState
import no.turlink.app.routes.RouteWords
import no.turlink.app.ui.fieldAutofill
import no.turlink.app.ui.theme.ButtonShape
import no.turlink.app.ui.theme.WebIcon
import no.turlink.app.ui.theme.fieldColors

/** The count belongs in the search field. Unknown results keep a neutral label until the first answer. */
@Composable
internal fun routeHint(
    state: RouteFinderState,
    words: RouteWords,
    search: Boolean,
): String {
    val total = state.total ?: return stringResource(if (search) R.string.routes_search else R.string.map_finder_tab_public)
    return when {
        search && total == 1 -> stringResource(R.string.finder_routes_search_count_one)
        search -> stringResource(R.string.finder_routes_search_count, words.count(total))
        total == 1 -> stringResource(R.string.finder_routes_count_one)
        else -> stringResource(R.string.finder_routes_count, words.count(total))
    }
}

/** One field across the three finder tabs. Large letters put the activity on a line of its own. */
@Composable
internal fun FinderSearchBar(
    value: String,
    hint: String,
    onValue: (String) -> Unit,
    onSubmit: () -> Unit,
    onFocus: () -> Unit,
    activity: String? = null,
    onActivity: () -> Unit = {},
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val separate = LocalDensity.current.fontScale > 1.25f
    val action: @Composable () -> Unit = {
        if (activity != null) {
            val label = stringResource(R.string.routes_activities_label)
            TextButton(
                onClick = {
                    keyboard?.hide()
                    onActivity()
                },
                modifier =
                    Modifier
                        .then(if (separate) Modifier.fillMaxWidth() else Modifier.widthIn(max = 144.dp))
                        .heightIn(min = 48.dp)
                        .testTag("route-activities")
                        .semantics {
                            contentDescription = label
                            stateDescription = activity
                        },
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(activity, modifier = Modifier.weight(1f, fill = false))
                    WebIcon(R.drawable.ic_web_chevron_down, size = 16.dp)
                }
            }
        }
    }
    Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        OutlinedTextField(
            value = value,
            onValueChange = onValue,
            placeholder = {
                Text(
                    hint,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = if (activity != null) Modifier.testTag("route-area") else Modifier,
                )
            },
            leadingIcon = { WebIcon(R.drawable.ic_web_search, size = 18.dp) },
            trailingIcon = if (activity != null && !separate) action else null,
            singleLine = true,
            shape = ButtonShape,
            colors = fieldColors(),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions =
                KeyboardActions(onSearch = {
                    keyboard?.hide()
                    onSubmit()
                }),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(if (activity == null) "map-finder-search" else "route-search")
                    .onFocusChanged { if (it.isFocused) onFocus() }
                    .fieldAutofill(),
        )
        if (separate) action()
    }
}

/** Keep space for rows while a slow search is in flight. */
@Composable
internal fun PendingRouteRows() {
    val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.075f)
    Column {
        repeat(5) { index ->
            Row(
                Modifier.fillMaxWidth().height(62.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Spacer(Modifier.size(44.dp).background(muted, ButtonShape))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Spacer(Modifier.fillMaxWidth(if (index % 2 == 0) 0.7f else 0.5f).height(14.dp).background(muted, ButtonShape))
                    Spacer(Modifier.fillMaxWidth(0.36f).height(10.dp).background(muted, ButtonShape))
                }
            }
        }
    }
}
