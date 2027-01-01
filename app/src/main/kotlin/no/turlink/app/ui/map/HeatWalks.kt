package no.turlink.app.ui.map

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import no.turlink.app.i18n.AppLocale
import no.turlink.app.recording.NumbersFormat
import no.turlink.app.routes.RoutePaths
import no.turlink.app.routes.RouteWords
import no.turlink.app.trips.HeatTrail
import no.turlink.app.trips.TracksView
import java.util.concurrent.atomic.AtomicInteger

/** One answer owns its local hit indices. Old tiles cannot open a walk from another answer. */
internal class HeatWalks(
    val trails: List<HeatTrail>,
) {
    val generation = next.incrementAndGet()
    private val byTrip by lazy(LazyThreadSafetyMode.NONE) { trails.asSequence().flatMap { it.walks }.associateBy { it.uuid } }

    /** Use the latest words, but never a previous crop of a shared walk. */
    fun refreshed(walk: Trail.Walk): Trail.Walk? = byTrip[walk.row.uuid]?.takeIf { it.lines == walk.row.lines }?.let { walk.copy(row = it) }

    private companion object {
        val next = AtomicInteger()
    }
}

/** A stationary pointer belongs to the layer it hit. An unrelated background answer leaves it in place. */
internal class TrailHover(
    private val trail: Trail,
    paths: RoutePaths?,
) {
    private val walker = (trail as? Trail.Public)?.hit?.let { hit -> paths?.walkers?.firstOrNull { it.id == hit.id } }
    private val publication = paths?.tiles

    fun visible(
        paths: RoutePaths?,
        tracks: TracksView,
        heat: HeatWalks,
    ): Trail? =
        when (trail) {
            is Trail.Public -> trail.takeIf { paths != null && paths.shows(it) }
            is Trail.Walk -> {
                if (trail.fromHeat) {
                    heat.refreshed(trail)
                } else {
                    val kept = tracks.owners.indices.filter { tracks.owners[it] == trail.row.uuid }
                    trail.takeIf { kept.isNotEmpty() && kept.map(tracks.lines::get) == it.row.lines }
                }
            }
        }

    private fun RoutePaths.shows(item: Trail.Public): Boolean {
        val hit = item.hit
        if (hit.dot) return dots.any { it.id == hit.id }
        if (!near) return false
        if (walker != null) return walker in walkers
        if (tiles == null || tiles != publication || filtering && hit.id !in front) return false
        return hit.activity == null || activities.any { it.code == hit.activity }
    }
}

/** Pointer feedback only. A touch or click uses the same card as every other line. */
@Composable
internal fun HeatPoint(pointed: Trail?) {
    if (pointed == null) return
    val language = AppLocale.of(LocalConfiguration.current).tag
    val texts = tripTexts(language)
    val resources = LocalResources.current
    val words = RouteWords(NumbersFormat.style(language)) { id, args -> resources.getString(id, *args) }
    Popup(alignment = Alignment.TopCenter) {
        Pane(Modifier.padding(top = 88.dp).widthIn(max = 360.dp)) {
            Column(Modifier.padding(horizontal = SheetInset, vertical = 8.dp)) {
                val name =
                    when (pointed) {
                        is Trail.Public -> with(pointed.hit) { words.titleOnMap(name, number, activity, boat, place) }
                        is Trail.Walk -> texts.title(pointed.row)
                    }
                val detail =
                    when (pointed) {
                        is Trail.Public -> pointed.hit.lengthM?.let(words::distance)
                        is Trail.Walk -> {
                            val row = pointed.row
                            val date = texts.day(row).takeIf { !row.name.isNullOrBlank() && it.isNotBlank() }
                            listOfNotNull(date, row.distanceM?.let(texts::distance)).joinToString(" · ")
                        }
                    }
                Text(name, style = MaterialTheme.typography.titleSmall)
                if (!detail.isNullOrBlank()) Text(detail, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
