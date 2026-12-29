package no.turlink.app.ui.warnings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.turlink.app.R
import no.turlink.app.i18n.AppLocale
import no.turlink.app.ui.theme.WarningColors
import no.turlink.app.ui.theme.figures
import no.turlink.app.warnings.Detail
import no.turlink.app.warnings.Source
import no.turlink.app.warnings.WarningLanguage
import no.turlink.app.warnings.WarningWords

/*
 * The parts the warnings' dialog is put together of, as `warning-sheet.css` and `warning-rows.css` set them.
 */

/** Text this much larger than usual has a label over its value, not beside it. */
private const val LARGE_TEXT = 1.3f

private val LabelWidth = 148.dp

/** A label with a word longer than this stands over its value. */
private const val LONG_WORD = 17

/** The words in the language of the screen. */
@Composable
internal fun rememberWarningWords(): WarningWords {
    val language = AppLocale.of(LocalConfiguration.current).tag
    val resources = LocalResources.current
    return remember(language, resources) {
        WarningWords(language) { id, args -> if (args.isEmpty()) resources.getString(id) else resources.getString(id, *args) }
    }
}

internal val bodyStyle: TextStyle
    @Composable get() =
        MaterialTheme.typography.bodyMedium
            .figures()
            .copy(fontSize = 15.sp, lineHeight = 22.sp)

internal val quietStyle: TextStyle
    @Composable get() = bodyStyle.copy(fontSize = 14.sp, lineHeight = 20.sp)

/**
 * NVE's or MET's words, marked with their [language] so that TalkBack reads them in it. With no [language] they are read as
 * the screen's own.
 */
@Composable
internal fun Theirs(
    text: String,
    language: WarningLanguage?,
    modifier: Modifier = Modifier,
    style: TextStyle = bodyStyle,
    color: Color = Color.Unspecified,
    weight: FontWeight? = null,
) {
    val said =
        remember(text, language) {
            buildAnnotatedString {
                if (language == null) append(text) else withStyle(SpanStyle(localeList = LocaleList(language.wire))) { append(text) }
            }
        }
    Text(said, modifier = modifier, style = style, color = color, fontWeight = weight)
}

@Composable
internal fun Body(
    text: String,
    modifier: Modifier = Modifier,
    weight: FontWeight? = null,
) {
    Text(text, modifier = modifier, style = bodyStyle, fontWeight = weight)
}

@Composable
internal fun Quiet(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(text, modifier = modifier, style = quietStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/**
 * The level's sign: a disc in its colour with [sign] on it, as on the map. The words beside it say the same, so a screen
 * reader is not told it.
 */
@Composable
internal fun Badge(
    level: Int?,
    sign: String,
    size: Dp = 32.dp,
) {
    // It grows a little with the text, and its number with it: any more and the words beside it have no room.
    val grown = size * LocalDensity.current.fontScale.coerceIn(1f, 1.25f)
    val number = with(LocalDensity.current) { (grown * 0.47f).toSp() }
    Box(
        Modifier
            .size(grown)
            .background(WarningColors.of(level), CircleShape)
            // The darkest is near the dark theme's own ground.
            .border(BorderStroke(1.dp, MaterialTheme.colorScheme.outline), CircleShape)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        Text(
            sign,
            style = bodyStyle.copy(fontSize = number, lineHeight = number * 1.2f),
            fontWeight = FontWeight.Bold,
            color = WarningColors.on(level),
        )
    }
}

/** A warning's head: its sign, what it is and, under that, where and when. */
@Composable
internal fun Head(
    level: Int?,
    sign: String,
    title: String,
    modifier: Modifier = Modifier,
    under: @Composable ColumnScope.() -> Unit,
) {
    val whole = modifier.fillMaxWidth().testTag("map-warning-level").semantics(mergeDescendants = true) {}
    val words: @Composable ColumnScope.() -> Unit = {
        Text(title, style = bodyStyle.copy(fontSize = 18.sp, lineHeight = 24.sp), fontWeight = FontWeight.Bold)
        under()
    }
    // With large text the sign stands over the words, which otherwise break inside themselves beside it.
    if (largeText()) {
        Column(whole, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Badge(level, sign, 48.dp)
            Column(content = words)
        }
    } else {
        Row(whole, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Badge(level, sign, 48.dp)
            Column(Modifier.weight(1f), content = words)
        }
    }
}

@Composable
internal fun largeText(): Boolean = LocalDensity.current.fontScale >= LARGE_TEXT

/** A part of its own, under a line. */
@Composable
internal fun Part(
    modifier: Modifier = Modifier,
    heading: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HorizontalDivider(Modifier.padding(bottom = 4.dp), color = MaterialTheme.colorScheme.outlineVariant)
        if (heading != null) Heading(heading)
        content()
    }
}

@Composable
internal fun Heading(
    text: String,
    language: WarningLanguage? = null,
    modifier: Modifier = Modifier,
) {
    Theirs(
        text,
        language,
        modifier.semantics { heading() },
        style = bodyStyle.copy(fontSize = 16.sp),
        weight = FontWeight.Bold,
    )
}

/**
 * Labels and their values. [labels] is the language of the labels where they are the source's words, [values] that of the
 * values.
 */
@Composable
internal fun Facts(
    facts: List<Detail>,
    values: WarningLanguage?,
    labels: WarningLanguage? = null,
) {
    val large = largeText()
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(verticalArrangement = Arrangement.spacedBy(if (large) 8.dp else 4.dp)) {
        for (fact in facts) {
            val one = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}
            // A field nobody here knows is labelled by NVE's own long name, which a column of labels would cut in two.
            if (large || fact.label.split(' ').any { it.length > LONG_WORD }) {
                Column(one) {
                    Theirs(fact.label, labels, style = quietStyle, color = muted)
                    Theirs(fact.value, values)
                }
            } else {
                Row(one, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Theirs(fact.label, labels, Modifier.width(LabelWidth), color = muted)
                    Theirs(fact.value, values, Modifier.weight(1f))
                }
            }
        }
    }
}

/** A row of a list, which is pressed to read: a sign and the words beside it. */
@Composable
internal fun WarningRow(
    level: Int?,
    sign: String,
    tag: String,
    first: Boolean,
    onClick: () -> Unit,
    /** Room at the sides of the row. 0 where the signs are to stand in line with the words over them. */
    side: Dp = 4.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        // A line between rows only: the parts have their own.
        if (!first) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .clickable(role = Role.Button, onClick = onClick)
                .heightIn(min = 48.dp)
                .testTag(tag)
                .padding(horizontal = side, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Badge(level, sign)
            Column(Modifier.weight(1f), content = content)
        }
    }
}

/** The source's own main text of a warning, the first thing read under its head. */
@Composable
internal fun Main(
    text: String?,
    language: WarningLanguage,
) {
    if (text == null) return
    Theirs(text, language, style = bodyStyle.copy(fontSize = 16.sp, lineHeight = 24.sp), weight = FontWeight.Medium)
}

/** When the danger increases and decreases. */
@Composable
internal fun Changes(lines: List<String>) {
    for (line in lines) Body(line, weight = FontWeight.Bold)
}

/** When a warning holds, was published and comes next. */
@Composable
internal fun Times(lines: List<String>) {
    if (lines.isEmpty()) return
    Column { for (line in lines) Quiet(line) }
}

/** Every field with no place of its own: nothing NVE or MET send is left out (map-screen R52). */
@Composable
internal fun More(
    details: List<Detail>,
    words: WarningWords,
) {
    if (details.isEmpty()) return
    Part(heading = words.text(R.string.warnings_more)) { Facts(details, values = words.language) }
}

/** NVE and MET translate only parts into English. */
@Composable
internal fun English(words: WarningWords) {
    if (words.language == WarningLanguage.EN) Quiet(words.text(R.string.warnings_english))
}

/**
 * The level above differs from the text's own: that the text is older, fetched [at], and where the newer one is read where
 * there is a page for it.
 */
@Composable
internal fun LevelChanged(
    words: WarningWords,
    at: Long,
    link: (() -> Unit)?,
) {
    Column(Modifier.testTag("map-warning-changed")) {
        Body(words.text(R.string.warnings_level_changed, words.times.stamp(at)), weight = FontWeight.Bold)
        if (link != null) Link(words.text(R.string.warnings_read_on_varsom), link)
    }
}

/** A source that cannot be told from: never "no warning". */
@Composable
internal fun Unavailable(
    content: SheetContent,
    words: WarningWords,
    source: Source,
) {
    val text = if (content.coming(source)) words.text(R.string.map_warnings_fetching) else words.unavailable(source)
    Body(text, Modifier.testTag("map-warning-unavailable"))
}

internal fun fact(
    field: String,
    label: String,
    value: String,
) = Detail(field, label, value)

/** A link, which opens in the phone's browser and only on a press. */
@Composable
internal fun Link(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .then(modifier),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(text, style = quietStyle, textDecoration = TextDecoration.Underline)
    }
}
