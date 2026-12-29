package no.turlink.app.ui.account

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import no.turlink.app.R
import no.turlink.app.account.AccountMessage
import no.turlink.app.ui.fieldAutofill
import no.turlink.app.ui.readWhenSeen
import no.turlink.app.ui.theme.ButtonShape
import no.turlink.app.ui.theme.LocalLook
import no.turlink.app.ui.theme.Motion
import no.turlink.app.ui.theme.MotionPane
import no.turlink.app.ui.theme.Unfolding
import no.turlink.app.ui.theme.WebIcon

/** The shape of the account screens' buttons, fields and panels. */
internal val AccountShape = ButtonShape

/** The height of a main button: a comfortable target with gloves on. */
internal val AccountButtonHeight = 52.dp

/** A full-width main button's modifier, shared by the account screens. */
internal fun Modifier.accountButton(): Modifier = fillMaxWidth().heightIn(min = AccountButtonHeight)

/** A screen's heading and the sentence under it. */
@Composable
internal fun AccountHeading(
    title: String,
    intro: String? = null,
    tag: String? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            modifier = if (tag != null) Modifier.testTag(tag) else Modifier,
        )
        intro?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * How an action went, announced to screen readers when it appears. An error is `account-error`, a success or a fact `account-notice`.
 * It opens and closes; [over] is the room to what is over it, which comes and goes with it.
 */
@Composable
internal fun AccountMessageLine(
    message: AccountMessage?,
    contactEmail: String? = null,
    over: Dp = 0.dp,
    /** The line has been on the screen ([readWhenSeen]). */
    onSeen: () -> Unit = {},
) = Unfolding(message?.let { it to contactEmail }) { (said, contact) ->
    MessageWords(said, Modifier.fillMaxWidth().padding(top = over), contact, onSeen)
}

/** The words of [AccountMessageLine], where what they stand in comes and goes itself. */
@Composable
private fun MessageWords(
    message: AccountMessage,
    modifier: Modifier = Modifier,
    contactEmail: String? = null,
    onSeen: () -> Unit = {},
) {
    val line = stringResource(message.textRes)
    Text(
        text = if (contactEmail == null) line else "$line " + stringResource(R.string.account_error_banned_contact, contactEmail),
        style = MaterialTheme.typography.bodyMedium,
        color = if (message.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary,
        modifier =
            modifier
                .testTag(if (message.isError) "account-error" else "account-notice")
                .readWhenSeen(message, onSeen)
                .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/**
 * A refusal said in the profile, at the section it is about, where it covers nothing. It scrolls itself into sight: a long list
 * can put its place below the window. [answers] tells one refusal from the same one said again.
 */
@Composable
internal fun SectionRefusal(
    message: AccountMessage?,
    answers: Int,
    onSeen: () -> Unit = {},
) {
    val sight = remember { BringIntoViewRequester() }
    Unfolding(message) {
        Box(Modifier.bringIntoViewRequester(sight).padding(vertical = 8.dp)) { MessageWords(it, Modifier.fillMaxWidth(), onSeen = onSeen) }
    }
    LaunchedEffect(message, answers) {
        if (message == null) return@LaunchedEffect
        sight.bringIntoView()
        // It opens, and so may the list it is in: the scroll stops short, so once more when they are open.
        Animatable(0f).animateTo(1f, Motion.pane())
        withFrameNanos { }
        sight.bringIntoView()
    }
}

/** A thin bar while something is under way, with the room [over] it that comes and goes with it. */
@Composable
internal fun AccountBusyBar(
    busy: Boolean,
    over: Dp = 0.dp,
) = Unfolding(busy) { LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = over).testTag("account-busy")) }

/** Between the parts of a form ([AccountForm]). */
internal val FormGap = 16.dp

/** The keyboard and password presentation, independent of a field's autofill policy. */
internal enum class FieldKind(
    val keyboard: KeyboardType,
) {
    Name(KeyboardType.Text),
    Username(KeyboardType.Ascii),
    Email(KeyboardType.Email),
    Password(KeyboardType.Password),
    Decimal(KeyboardType.Decimal),
    Integer(KeyboardType.Number),
}

/**
 * A text field of the account forms, with the look of the site's: the label over a bordered box with an [icon] (`TextField.vue`),
 * or, in a [grouped] field, inside its row of the login's one box (`FieldRow.vue`). A password is hidden, with a button that shows
 * it; the show state is not saved anywhere, and nor is the text of a password.
 *
 * @param tag the field's `testTag` (`account-field-…`).
 * @param placeholder what the empty field shows, faint.
 */
@Composable
internal fun AccountField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    tag: String,
    kind: FieldKind,
    modifier: Modifier = Modifier,
    loginHint: ContentType? = null,
    last: Boolean = false,
    placeholder: String? = null,
    @DrawableRes icon: Int? = null,
    grouped: Boolean = false,
    onDone: () -> Unit = {},
) {
    val secret = kind == FieldKind.Password
    var shown by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val colors = MaterialTheme.colorScheme
    val words = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface, fontSize = if (grouped) 17.sp else 16.sp)
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = words,
        cursorBrush = SolidColor(colors.primary),
        interactionSource = interaction,
        visualTransformation = if (secret && !shown) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions =
            KeyboardOptions(
                keyboardType = kind.keyboard,
                imeAction = if (last) ImeAction.Done else ImeAction.Next,
                autoCorrectEnabled = false,
            ),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(tag)
                .fieldAutofill(loginHint),
        decorationBox = { input ->
            val boxed = @Composable {
                Box {
                    if (value.isEmpty() && placeholder != null) Text(placeholder, style = words, color = LocalLook.current.faint)
                    input()
                }
            }
            val eye = @Composable {
                if (secret) PasswordToggle(shown, tag) { shown = !shown }
            }
            if (grouped) {
                val ring = if (focused) Modifier.border(2.dp, colors.primary, AccountShape) else Modifier
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp).then(ring)) {
                    Column(modifier = Modifier.weight(1f).padding(start = 16.dp, end = 8.dp, top = 9.dp, bottom = 9.dp)) {
                        Text(label, style = MaterialTheme.typography.bodySmall, fontSize = 13.sp, color = colors.onSurfaceVariant)
                        boxed()
                    }
                    eye()
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .background(colors.background.copy(alpha = 0.83f), ButtonShape)
                                .border(
                                    if (focused) 2.dp else 1.dp,
                                    if (focused) colors.primary else LocalLook.current.fieldEdge,
                                    ButtonShape,
                                ),
                    ) {
                        icon?.let { WebIcon(it, Modifier.padding(start = 12.dp), tint = colors.onSurfaceVariant, size = 19.dp) }
                        Box(Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 11.dp)) { boxed() }
                        eye()
                    }
                }
            }
        },
    )
}

/** The eye that shows a password, and the crossed one that hides it again. */
@Composable
private fun PasswordToggle(
    shown: Boolean,
    tag: String,
    onToggle: () -> Unit,
) {
    // "Show" alone does not say what; the field's own label is the password's.
    val label = stringResource(if (shown) R.string.account_password_hide_field else R.string.account_password_show_field)
    IconButton(
        onClick = onToggle,
        modifier = Modifier.padding(end = 4.dp).semantics { contentDescription = label }.testTag("$tag-toggle"),
    ) {
        WebIcon(
            if (shown) R.drawable.ic_web_eye_off else R.drawable.ic_web_eye,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** The login's two fields as one box with a hairline between them (`.field-group`). */
@Composable
internal fun AccountFieldGroup(
    first: @Composable () -> Unit,
    second: @Composable () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface, AccountShape)
                .border(1.dp, MaterialTheme.colorScheme.outline, AccountShape),
    ) {
        first()
        HorizontalDivider()
        second()
    }
}

/**
 * A line that is said over the page, at its foot, as the site's: how an action on the profile or a setting went. It comes and goes
 * with a movement, and a notice goes by itself ([onNoticeShown]); a refusal stays until something else is done.
 */
@Composable
internal fun AccountToast(
    message: AccountMessage?,
    saves: Int,
    onNoticeShown: (AccountMessage) -> Unit,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(message, saves) {
        if (message != null && !message.isError) {
            delay(if (message == AccountMessage.PasskeyAdded) LONG_NOTICE_MS else NOTICE_MS)
            onNoticeShown(message)
        }
    }
    MotionPane(
        shown = message,
        enter = Motion.slideIn(Motion.Edge.BOTTOM) + Motion.fade(),
        exit = Motion.slideOut(Motion.Edge.BOTTOM) + Motion.fadeAway(),
        modifier = modifier.padding(horizontal = 16.dp, vertical = 12.dp),
    ) { said ->
        Surface(
            shape = AccountShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            shadowElevation = 6.dp,
        ) {
            Box(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) { MessageWords(said) }
        }
    }
}

/** How long the site shows a notice, and longer where there is more to read (`Profile.vue`). */
private const val NOTICE_MS = 6_000L
private const val LONG_NOTICE_MS = 12_000L
