package no.turlink.app.contributions

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import no.turlink.app.R
import no.turlink.app.contributions.editor.title
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.ui.map.PhotoImage
import no.turlink.app.ui.theme.ButtonShape
import no.turlink.app.ui.theme.MainButton
import no.turlink.app.ui.theme.fieldColors
import java.time.Month
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

/** Advance only after previewing the exact cut, entering details, choosing attachments and granting both consents. */
@Composable
internal fun PublicationSteps(
    visit: ContributionSession,
    source: Publication,
    draft: Draft,
    language: String,
) {
    val page = visit.page
    val change: (Draft) -> Unit = { if (!visit.busy) visit.draft = it }
    val heading =
        listOf(
            R.string.contribute_preview,
            R.string.contribute_details,
            R.string.contribute_sharing,
            R.string.contribute_review,
        )[page]
    val final = page == 3
    val validCut = draft.cut.last - draft.cut.first in 1..99999 && source.metres[draft.cut.last] > source.metres[draft.cut.first]
    val allowed =
        when (page) {
            0 -> validCut && (source.gaps(draft.cut) == 0 || draft.join)
            1 ->
                draft.title.isNotBlank() &&
                    draft.title.length <= 120 &&
                    draft.description.length <= 4000 &&
                    (draft.finish != "loop" || source.loopAllowed(draft.cut))
            2 -> true
            else -> draft.accepted && draft.walked
        }
    Column(Modifier.testTag("walk-publication")) {
        key(page) {
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("${page + 1} / 4   ·   ${stringResource(heading)}", style = MaterialTheme.typography.titleLarge)
                when (page) {
                    0 -> CutStep(source, draft, language, validCut, change)
                    1 -> RouteDetails(draft, language, source.loopAllowed(draft.cut), change)
                    2 -> SelectAttachments(visit, source, draft, change)
                    3 -> ReviewCopy(visit, source, draft, language, change)
                }
            }
        }
        MainButton(
            onClick = { if (final) visit.submit(language) else visit.page++ },
            modifier =
                Modifier
                    .padding(
                        horizontal = 16.dp,
                        vertical = 8.dp,
                    ).fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag(if (final) "walk-submit" else "walk-next"),
            enabled = allowed && !visit.busy,
        ) { Text(stringResource(if (final) R.string.contribute_send else R.string.contribute_next)) }
    }
}

@Composable
private fun CutStep(
    source: Publication,
    draft: Draft,
    language: String,
    valid: Boolean,
    change: (Draft) -> Unit,
) {
    val cut = draft.cut
    val last = source.walk.points.lastIndex
    val open = source.section(cut)
    val style = NumbersFormat.style(language)
    val gaps = source.gaps(cut)
    Text(stringResource(R.string.contribute_audience))
    Text(stringResource(R.string.contribute_cut))
    WalkMap(open, listOf(open.first().at, open.last().at), Modifier.fillMaxWidth().height(224.dp), showJoins = true)
    Text(
        stringResource(
            R.string.contribute_cut_ends,
            NumbersFormat.metres(source.metres[cut.first], style),
            NumbersFormat.metres(
                source.metres.last() - source.metres[cut.last],
                style,
            ),
        ),
    )
    if (source.hasLongLeg(cut)) Text(stringResource(R.string.contribute_long_leg))
    val initial = remember(source) { source.initial().cut }
    if (initial != cut) {
        TextButton({ change(draft.resized(initial)) }) { Text(stringResource(R.string.contribute_restore_trim)) }
    }
    if (gaps > 0) {
        Text(stringResource(R.string.contribute_bridges))
        Check("walk-join", stringResource(R.string.contribute_confirm_joins, gaps), draft.join) { change(draft.copy(join = it)) }
    }
    listOf(true, false).forEach { start ->
        val label = stringResource(if (start) R.string.trim_from else R.string.trim_to)
        val index = if (start) cut.first else cut.last
        Text("$label · ${NumbersFormat.distanceKm(source.metres[index],style)}")
        Slider(
            value = index.toFloat(),
            onValueChange = {
                val i = it.roundToInt()
                val changed = if (start) i.coerceAtMost(cut.last - 1)..cut.last else cut.first..i.coerceAtLeast(cut.first + 1)
                if (cut != changed) change(draft.resized(changed))
            },
            valueRange = 0f..last.toFloat(),
            modifier =
                Modifier.testTag(if (start) "walk-cut-start" else "walk-cut-end").semantics {
                    contentDescription =
                        label
                },
        )
    }
    if (!valid) Text(stringResource(R.string.contribute_invalid_line), color = MaterialTheme.colorScheme.error)
}

private val activities =
    mapOf(
        "walking" to R.string.routes_activity_walking,
        "skiing" to R.string.routes_activity_skiing,
        "cycling" to R.string.routes_activity_cycling,
        "paddling" to R.string.routes_activity_paddling,
        "riding" to R.string.routes_activity_riding,
        "snowshoeing" to R.string.routes_activity_snowshoeing,
        "climbing" to R.string.routes_activity_climbing,
        "other" to R.string.routes_activity_other,
    )
private val grades =
    mapOf(
        "easy" to R.string.routes_grade_easy,
        "medium" to R.string.routes_grade_medium,
        "demanding" to R.string.routes_grade_demanding,
        "expert" to R.string.routes_grade_expert,
    )
private val finishes =
    mapOf(
        "one_way" to R.string.routes_finish_one_way,
        "loop" to R.string.routes_shape_loop,
        "return_same_way" to R.string.routes_finish_return_same_way,
    )
private val suitability =
    mapOf(
        "children" to R.string.contribute_suitable_children,
        "stroller" to R.string.contribute_suitable_stroller,
        "wheelchair" to R.string.contribute_suitable_wheelchair,
    )

private fun <T> Set<T>.toggle(item: T) = if (item in this) this - item else this + item

@Composable
private fun Words(
    tag: String,
    label: Int,
    value: String,
    size: Int,
    change: (String) -> Unit,
) {
    val singleLine = size == 120
    OutlinedTextField(
        value,
        { if (it.length <= size || it.length < value.length) change(it) },
        label = { Text(stringResource(label)) },
        modifier = Modifier.fillMaxWidth().testTag(tag),
        colors = fieldColors(),
        shape = ButtonShape,
        singleLine = singleLine,
        maxLines = if (singleLine) 1 else 6,
        isError = value.length > size,
    )
}

@Composable
private fun Choice(
    label: Int,
    items: Map<String, Int>,
    value: String,
    change: (String) -> Unit,
) {
    Text(stringResource(label), style = MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { (code, word) ->
            FilterChip(code == value, { change(code) }, label = { Text(stringResource(word)) })
        }
    }
}

private fun month(
    month: Int,
    language: String,
) = Month.of(month).getDisplayName(TextStyle.SHORT, Locale.forLanguageTag(language))

@Composable
private fun RouteDetails(
    d: Draft,
    language: String,
    loop: Boolean,
    change: (Draft) -> Unit,
) {
    Words("walk-title", R.string.contribute_title, d.title, 120) { change(d.copy(title = it)) }
    Words("walk-description", R.string.contribute_description, d.description, 4000) { change(d.copy(description = it)) }
    Choice(R.string.contribute_activity, activities, d.activity) { change(d.copy(activity = it)) }
    Choice(R.string.contribute_grade, grades, d.grade) { change(d.copy(grade = it)) }
    Choice(R.string.contribute_finish, finishes, d.finish) { change(d.copy(finish = it)) }
    if (!loop && d.finish == "loop") Text(stringResource(R.string.contribute_loop_gap), color = MaterialTheme.colorScheme.error)
    Text(stringResource(R.string.contribute_months), style = MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (m in 1..12) FilterChip(m in d.months, { change(d.copy(months = d.months.toggle(m))) }, label = { Text(month(m, language)) })
    }
    suitability.forEach { (key, label) ->
        Check("walk-suitable-$key", stringResource(label), key in d.suitable) { change(d.copy(suitable = d.suitable.toggle(key))) }
    }
    Words("walk-access", R.string.contribute_access, d.access, 1000) { change(d.copy(access = it)) }
}

@Composable
private fun Check(
    tag: String,
    label: String,
    checked: Boolean,
    toggle: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(
                min = 48.dp,
            ).testTag(tag)
            .toggleable(checked, role = Role.Checkbox, onValueChange = toggle)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Checkbox(checked, null)
        Text(label)
    }
}

@Composable
private fun SelectAttachments(
    visit: ContributionSession,
    source: Publication,
    d: Draft,
    change: (Draft) -> Unit,
) {
    val places = source.walk.places.filter { source.includes(it, d.cut) }
    val eligible by produceState<List<WalkPhoto>?>(null, source, d.cut, d.places) {
        value = withContext(Dispatchers.Default) { source.eligible(d) }
    }
    Text(stringResource(if (places.isEmpty()) R.string.contribute_no_places else R.string.contribute_walk_places))
    places.forEach { place ->
        Check("walk-include-place-${place.id}", place.title() + if (place.note.isBlank()) "" else "\n${place.note}", place.id in d.places) {
            val selected = d.places.toggle(place.id)
            val removed =
                source.walk.photos
                    .filter { it.placeId != null && it.placeId !in selected }
                    .map { it.id }
                    .toSet()
            change(d.copy(places = selected, photos = d.photos - removed))
        }
    }
    if (source.walk.photos.isNotEmpty()) {
        Text(stringResource(R.string.contribute_include), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.contribute_photo_hint))
        Text(stringResource(R.string.contribute_confirm_note))
        eligible?.forEachIndexed { index, photo ->
            val marker = places.firstOrNull { it.id == photo.placeId }
            val caption = marker?.title() ?: stringResource(R.string.contribute_photo, index + 1, eligible.orEmpty().size)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Thumbnail(visit, photo, caption)
                Check("walk-include-photo-${photo.id}", caption, photo.id in d.photos) {
                    if (marker == null || marker.id in d.places) change(d.copy(photos = d.photos.toggle(photo.id)))
                }
            }
        }
    }
    Check("walk-author", stringResource(R.string.contribute_author), d.author) { change(d.copy(author = it)) }
    Text(stringResource(if (d.author) R.string.contribute_copy_rights else R.string.contribute_anonymous))
    Text(stringResource(R.string.contribute_licence), style = MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("CC-BY-4.0", "CC0").forEach { licence ->
            FilterChip(licence == d.licence, { change(d.copy(licence = licence)) }, label = { Text(licence) })
        }
    }
    Text(stringResource(if (d.licence == "CC0") R.string.contribute_cc0 else R.string.contribute_by))
}

@Composable
private fun Thumbnail(
    visit: ContributionSession,
    photo: WalkPhoto,
    caption: String,
) {
    PhotoImage("${visit.owner}/${photo.id}", caption, Modifier.size(76.dp)) { visit.api.image(photo.id, true) }
}

@Composable
private fun ReviewCopy(
    visit: ContributionSession,
    source: Publication,
    d: Draft,
    language: String,
    change: (Draft) -> Unit,
) {
    val places = source.walk.places.filter { it.id in d.places }
    val photos = source.walk.photos.filter { it.id in d.photos }
    Text(d.title, style = MaterialTheme.typography.headlineSmall)
    WalkMap(
        source.section(d.cut),
        places.map { it.at } + photos.mapNotNull { it.at },
        Modifier.fillMaxWidth().height(222.dp),
        showJoins = true,
    )
    Text(
        listOf(activities.getValue(d.activity), grades.getValue(d.grade), finishes.getValue(d.finish))
            .map {
                stringResource(it)
            }.joinToString(" · "),
    )
    if (d.months.isNotEmpty()) Text(d.months.sorted().joinToString(" · ") { month(it, language) })
    d.suitable.forEach { Text(stringResource(suitability.getValue(it))) }
    if (d.description.isNotBlank()) Text(d.description)
    if (d.access.isNotBlank()) Text(d.access)
    places.forEach { Text(listOf(it.title(), it.note).filter(String::isNotBlank).joinToString(" · ")) }
    if (photos.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            photos.forEachIndexed { i, photo -> Thumbnail(visit, photo, stringResource(R.string.contribute_photo, i + 1, photos.size)) }
        }
        Text(stringResource(R.string.contribute_confirm_note))
    }
    Text(stringResource(if (d.author) R.string.contribute_author else R.string.contribute_anonymous))
    Text(stringResource(R.string.contribute_public))
    Check("walk-walked", stringResource(R.string.contribute_walked), d.walked) { change(d.copy(walked = it)) }
    Check("walk-accepted", stringResource(R.string.contribute_terms, d.licence), d.accepted) { change(d.copy(accepted = it)) }
}
