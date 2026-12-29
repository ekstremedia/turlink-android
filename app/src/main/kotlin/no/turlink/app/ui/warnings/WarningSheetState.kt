package no.turlink.app.ui.warnings

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import no.turlink.app.warnings.ShownWarnings
import no.turlink.app.warnings.Source
import no.turlink.app.warnings.SourceState
import no.turlink.app.warnings.Texts
import no.turlink.app.warnings.WarningLanguage
import no.turlink.app.warnings.WarningsClient
import no.turlink.app.warnings.dayDate
import no.turlink.app.warnings.levelsOn

/** One warning, or one avalanche region, by what the list calls it: a region's number, a warning's id. */
data class Item(
    val source: Source,
    val id: String,
)

/** What the dialog shows: every warning, those at a pressed place, or one whole (map-screen R52). */
sealed interface SheetView {
    data object All : SheetView

    data class Here(
        val items: List<Item>,
    ) : SheetView

    data class One(
        val item: Item,
    ) : SheetView
}

/** The source whose whole warnings a view reads; the list reads avalanche's, for the names of its regions. */
private val SheetView.reads: Source?
    get() =
        when (this) {
            SheetView.All -> Source.AVALANCHE
            is SheetView.Here -> null
            is SheetView.One -> item.source
        }

/** One view on the way to the one on screen, which keeps how far it was read so that Back returns there. */
class Visit(
    val view: SheetView,
) {
    val scroll = ScrollState(0)
}

/**
 * The warnings' dialog, told what to open (map-screen R52). Whoever has the map keeps one for as long as the map is kept, calls
 * [open] from the chip, the panel, the layers panel, a pressed area or a route, and puts [WarningDialog] in the composition.
 *
 * It asks [client] for the whole warnings at each opening, and again when a newer list arrives while it is open. **A text
 * from before the list on screen is never given out**: it may say a lower level than the list does.
 */
@Stable
class WarningSheetState(
    /** The main thread's, as the client's is. */
    private val scope: CoroutineScope,
    private val client: WarningsClient,
) {
    /** The last answer about a source's texts, the list it was asked under and in which language. */
    private class Answer(
        val texts: Texts<*>,
        val list: Long?,
        val language: WarningLanguage,
    )

    /** What the question was about, so that the same is not asked twice in one opening. */
    private data class Question(
        val source: Source,
        val list: Long?,
        val language: WarningLanguage,
    )

    val shown: StateFlow<ShownWarnings> = client.shown

    /** The views behind the one on screen and that one, last. Empty while the dialog is closed. */
    var trail by mutableStateOf<List<Visit>>(emptyList())
        private set

    /** The view on screen, or null while the dialog is closed. */
    val view: SheetView? get() = trail.lastOrNull()?.view

    /** Today, tomorrow or the day after: what the day row has chosen. The layers panel's row is to read and set this one. */
    var day by mutableIntStateOf(0)

    private var language by mutableStateOf<WarningLanguage?>(null)
    private var read by mutableStateOf<Map<Source, Answer>>(emptyMap())
    private var asked: Question? = null
    private val latest = HashMap<Source, Int>()
    private var watching: Job? = null

    /** Opens the dialog at [view]; [day] sets the day row too, as a sign or a row that speaks of one day does. */
    fun open(
        view: SheetView,
        day: Int = this.day,
    ) {
        client.need()
        this.day = day.coerceIn(0, 2)
        trail = listOf(Visit(view))
        asked = null
        if (watching == null) watching = scope.launch { shown.collect { look() } }
        look()
    }

    /**
     * Opens what lies under one press: one warning whole, several as a list to choose from, the most serious first. An
     * avalanche region with no level that day is left out of the list when anything else is there.
     */
    fun openAt(
        items: List<Item>,
        day: Int = this.day,
    ) {
        if (items.isEmpty()) return
        val now = shown.value
        val levels = levelsOn(now.avalanche.days, dayDate(day.coerceIn(0, 2), now.at), now.at)

        fun level(item: Item): Int? =
            when (item.source) {
                Source.AVALANCHE -> item.id.toIntOrNull()?.let { levels?.get(it) }
                Source.FLOOD ->
                    now.flood.warnings
                        .firstOrNull { it.id == item.id }
                        ?.level
                Source.LANDSLIDE ->
                    now.landslide.warnings
                        .firstOrNull { it.id == item.id }
                        ?.level
                Source.WEATHER ->
                    now.weather
                        ?.warnings
                        ?.firstOrNull { it.id == item.id }
                        ?.level
            }
        val told =
            items
                .filterNot { it.source == Source.AVALANCHE && level(it) == null }
                .ifEmpty { items }
                .sortedByDescending { level(it) ?: -1 }
        open(if (told.size == 1) SheetView.One(told.first()) else SheetView.Here(told), day)
    }

    /** Goes on from the view on screen. The list of all is where one starts again: Back closes from there. */
    fun show(view: SheetView) {
        if (trail.isEmpty()) return
        trail = if (view == SheetView.All) listOf(trail.firstOrNull { it.view == view } ?: Visit(view)) else trail + Visit(view)
        look()
    }

    /** Back: to the list the warning was opened from, else out of the dialog. */
    fun back() {
        if (trail.size <= 1) return close()
        trail = trail.dropLast(1)
        look()
    }

    fun close() {
        watching?.cancel()
        watching = null
        asked = null
        trail = emptyList()
    }

    /** The language the texts are asked for in, said by the dialog, which knows the screen's. */
    fun speak(language: WarningLanguage) {
        this.language = language
        look()
    }

    /**
     * The whole warnings the view on screen may show beside [shown], or null while they are fetched. An answer asked under an
     * older list is shown only if it is itself no older than the list here.
     */
    fun texts(shown: ShownWarnings): Texts<*>? {
        val source = view?.reads ?: return null
        val last = read[source]?.takeIf { it.language == language } ?: return null
        val list = shown.fetched(source)
        val fetched = last.texts.fetched
        val newer = list != null && fetched != null && fetched >= list
        return last.texts.takeIf { last.list == list || newer }
    }

    private fun look() {
        val source = view?.reads
        val spoken = language
        val question = if (source != null && spoken != null) Question(source, shown.value.fetched(source), spoken) else null
        if (question == asked) return
        asked = question
        if (question != null) scope.launch { ask(question) }
    }

    private suspend fun ask(question: Question) {
        val (source, list, spoken) = question
        val mine = (latest[source] ?: 0) + 1
        latest[source] = mine
        // "Cannot be fetched" is not said while it is being fetched again.
        if (read[source]?.texts?.state == SourceState.UNAVAILABLE) read = read - source
        val texts: Texts<*> =
            when (source) {
                Source.AVALANCHE -> client.avalancheTexts(spoken)
                Source.FLOOD, Source.LANDSLIDE -> client.hazardTexts(source, spoken)
                Source.WEATHER -> client.metTexts(spoken)
            }
        // An earlier question that is answered late writes nothing.
        if (mine == latest[source]) read = read + (source to Answer(texts, list, spoken))
    }
}

/** From when the list's part of [source] is. */
internal fun ShownWarnings.fetched(source: Source): Long? =
    when (source) {
        Source.AVALANCHE -> avalanche.fetched
        Source.FLOOD -> flood.fetched
        Source.LANDSLIDE -> landslide.fetched
        Source.WEATHER -> weather?.fetched
    }
