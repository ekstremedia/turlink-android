package no.turlink.app.ui.theme

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp

/**
 * A question of the app's: its [title], what there is to say, and at the foot its [answers] under each other, the main one first, so that
 * they are as wide as each other and in view whatever the words over them need. The words scroll where the screen is low.
 */
@Composable
fun AppDialog(
    title: String,
    onDismiss: () -> Unit,
    answers: @Composable ColumnScope.() -> Unit,
    tag: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) = DialogFrame(
    tag = tag,
    onDismiss = onDismiss,
    title = { Text(title, modifier = if (tag != null) Modifier.testTag("$tag-title") else Modifier) },
    answers = { DialogAnswers(answers) },
    content = { DialogWords(content) },
)

/** [AppDialog] for one whose title, words and answers change while it is open. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun DialogFrame(
    tag: String?,
    onDismiss: () -> Unit,
    title: @Composable () -> Unit,
    answers: @Composable () -> Unit,
    content: @Composable () -> Unit,
) = AlertDialog(
    onDismissRequest = onDismiss,
    title = title,
    text = content,
    confirmButton = answers,
    shape = ButtonShape,
    // A dialog is its own window: the root's testTagsAsResourceId does not reach into it.
    modifier = Modifier.semantics { testTagsAsResourceId = true }.then(if (tag != null) Modifier.testTag(tag) else Modifier),
)

/** The words of a dialog, scrolled where they need more than there is. */
@Composable
fun DialogWords(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)

/** The answers of a dialog, under each other. */
@Composable
fun DialogAnswers(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)

/** One answer of a dialog, as wide as the others: filled where it is the [main] one, framed else, and red where it cannot be undone. */
@Composable
fun DialogAnswer(
    label: String,
    tag: String,
    onClick: () -> Unit,
    main: Boolean = false,
    danger: Boolean = false,
    enabled: Boolean = true,
) {
    val modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag)
    if (main) {
        MainButton(onClick, modifier, enabled, danger) { Text(label) }
    } else {
        FramedButton(onClick, modifier, enabled, danger) { Text(label) }
    }
}
