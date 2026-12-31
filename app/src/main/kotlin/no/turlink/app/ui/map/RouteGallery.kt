package no.turlink.app.ui.map

import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import no.turlink.app.R
import no.turlink.app.contributions.editor.placeLabel
import no.turlink.app.i18n.AppLocale
import no.turlink.app.routes.RoutePhoto
import no.turlink.app.routes.WalkerPlace
import no.turlink.app.ui.theme.ButtonShape
import no.turlink.app.ui.theme.WebIcon
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** Lazy thumbnails for the route or one of its places. A missing answer must not look like an empty album. */
@Composable
internal fun RouteCarousel(
    details: RouteShowcase,
    refresh: (() -> Unit)?,
    place: WalkerPlace? = null,
) {
    // Following uses a saved revision. Reading a place on that walk should work without network traffic.
    if (!details.requested && refresh == null) {
        TextButton(onClick = { details.requested = true }, modifier = Modifier.testTag("open-route-photos")) {
            Text(stringResource(R.string.route_photos_title))
        }
        return
    }
    LaunchedEffect(details) { details.requested = true }
    val all = details.photos
    val photos = if (place == null) all else all?.filter { it.belongsTo(place) }
    when {
        details.stale && refresh == null -> Text(stringResource(R.string.routes_community_changed))
        details.failed -> {
            Text(stringResource(R.string.route_photos_failure))
            TextButton(
                onClick = { if (details.stale) refresh?.invoke() else details.attempt++ },
                modifier = Modifier.testTag("route-photo-retry"),
            ) { Text(stringResource(R.string.route_photos_retry)) }
        }
        photos == null -> Text(stringResource(R.string.route_photos_loading))
        photos.isEmpty() -> if (place == null) Text(stringResource(R.string.route_photos_none))
        else -> {
            TextButton(
                onClick = { details.album = RouteShowcase.Album(photos, 0) },
                modifier = Modifier.testTag("open-route-photos"),
            ) { Text(stringResource(R.string.route_photos_title) + " (" + photos.size + ")") }
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp).testTag("photo-carousel"),
            ) {
                itemsIndexed(photos, key = { _, photo -> photo.id }) { index, photo ->
                    val pointer = remember { MutableInteractionSource() }
                    val hovered by pointer.collectIsHoveredAsState()
                    var focused by remember { mutableStateOf(false) }
                    DisposableEffect(details, hovered, focused) {
                        if (hovered || focused) details.pointedPhoto = photo.id
                        onDispose { if (details.pointedPhoto == photo.id) details.pointedPhoto = null }
                    }
                    PhotoImage(
                        key = photo.id,
                        description = stringResource(R.string.walk_editor_photo, index + 1, photos.size),
                        modifier =
                            Modifier
                                .size(100.dp)
                                .hoverable(pointer)
                                .onFocusChanged { focused = it.isFocused }
                                .clip(ButtonShape)
                                .testTag("route-photo-open-${photo.id}")
                                .clickable(role = Role.Button) { details.album = RouteShowcase.Album(photos, index) },
                    ) { details.image(photo.id, true) }
                }
            }
        }
    }
}

/** Only the visible page asks for a full-size photo. Opening it does not disturb the map or the list's position. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun RouteGallery(
    album: RouteShowcase.Album,
    details: RouteShowcase,
) {
    val close = { details.album = null }
    val items = album.entries
    val pager = rememberPagerState(initialPage = album.first, pageCount = { items.size })
    val scope = rememberCoroutineScope()
    val index = pager.currentPage
    val photo = items[index]
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }.testTag("route-photo-gallery"),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.walk_editor_photo, index + 1, items.size),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    CloseCross(stringResource(R.string.map_live_close), "route-photo-close", close)
                }
                HorizontalPager(state = pager, modifier = Modifier.weight(1f).fillMaxWidth()) { page ->
                    val current = items[page]
                    PhotoImage(
                        key = current.id,
                        description = stringResource(R.string.walk_editor_photo, page + 1, items.size),
                        modifier = Modifier.fillMaxSize(),
                        full = true,
                    ) { details.image(current.id, false) }
                }
                Caption(photo, details.places.firstOrNull(photo::belongsTo))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Step(previous = true, enabled = index > 0) { scope.launch { pager.animateScrollToPage(index - 1) } }
                    photo.at?.let { at ->
                        TextButton(
                            onClick = { details.show(at, photo) },
                            modifier = Modifier.weight(1f).testTag("route-photo-locate"),
                        ) { Text(stringResource(R.string.route_place_show)) }
                    }
                    Step(previous = false, enabled = index < items.lastIndex) { scope.launch { pager.animateScrollToPage(index + 1) } }
                }
            }
        }
    }
}

@Composable
private fun Caption(
    photo: RoutePhoto,
    place: WalkerPlace?,
) {
    val language = Locale.forLanguageTag(AppLocale.of(LocalConfiguration.current).tag)
    val date =
        photo.takenAtMs?.let {
            DateTimeFormatter
                .ofLocalizedDateTime(
                    FormatStyle.SHORT,
                ).withLocale(language)
                .withZone(ZoneId.systemDefault())
                .format(Instant.ofEpochMilli(it))
        }
    val name = place?.let { it.name ?: stringResource(placeLabel(it.kind)) }
    val text = listOfNotNull(name, photo.photographer, date).joinToString(" · ")
    if (text.isNotBlank()) Text(text, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
}

@Composable
internal fun Step(
    previous: Boolean,
    enabled: Boolean,
    step: () -> Unit,
) {
    val title = stringResource(if (previous) R.string.route_photos_previous else R.string.route_photos_next)
    IconButton(
        onClick = step,
        enabled = enabled,
        modifier = Modifier.testTag(if (previous) "route-photo-previous" else "route-photo-next").semantics { contentDescription = title },
    ) {
        WebIcon(R.drawable.ic_web_chevron_right, modifier = Modifier.rotate(if (previous) 180f else 0f))
    }
}
