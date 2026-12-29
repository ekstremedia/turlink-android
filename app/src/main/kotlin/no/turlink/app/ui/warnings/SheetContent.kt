package no.turlink.app.ui.warnings

import no.turlink.app.warnings.AreaWarning
import no.turlink.app.warnings.AvalancheText
import no.turlink.app.warnings.ForecastDay
import no.turlink.app.warnings.HazardText
import no.turlink.app.warnings.MetText
import no.turlink.app.warnings.ShownAreas
import no.turlink.app.warnings.ShownWarnings
import no.turlink.app.warnings.Source
import no.turlink.app.warnings.SourceState
import no.turlink.app.warnings.Texts
import no.turlink.app.warnings.WeatherWarning
import no.turlink.app.warnings.dayDate
import no.turlink.app.warnings.levelsOn
import java.time.LocalDate

/**
 * What the dialog is drawn from at one moment: the view, the day row, what the sources say and the whole warnings of the
 * source that is read ([texts] is null while they are fetched). The moment everything is read by is [shown]'s own, so that
 * the sheet turns to the new day with the client's tick.
 */
class SheetContent(
    val visit: Visit,
    /** How many views stand behind this one, itself counted. */
    val depth: Int,
    val day: Int,
    val shown: ShownWarnings,
    val texts: Texts<*>?,
) {
    val view: SheetView get() = visit.view
    val now: Long get() = shown.at

    /** The day the day row has chosen, in Norway. */
    val onDay: LocalDate get() = dayDate(day, now)

    /** The avalanche levels of that day, or null where the list cannot tell of it. */
    val levels: Map<Int, Int>? get() = levelsOn(shown.avalanche.days, onDay, now)

    val avalancheTexts: List<AvalancheText> get() = texts?.warnings?.filterIsInstance<AvalancheText>().orEmpty()

    /** A flood or landslide part of the list. */
    fun hazard(source: Source): ShownAreas<AreaWarning> = if (source == Source.FLOOD) shown.flood else shown.landslide

    /** A warning of that part that still holds, or null. */
    fun listedArea(
        source: Source,
        id: String,
    ): AreaWarning? = hazard(source).warnings.firstOrNull { it.id == id && it.to >= now }

    fun hazardText(id: String): HazardText? =
        texts?.warnings?.filterIsInstance<HazardText>()?.firstOrNull { it.id == id && (it.validTo ?: Long.MIN_VALUE) >= now }

    /** One of MET's warnings in the list, while it holds. */
    fun listedWeather(id: String): WeatherWarning? =
        shown.weather?.warnings?.firstOrNull { it.id == id && (it.to ?: Long.MAX_VALUE) >= now }

    fun metText(id: String): MetText? =
        texts?.warnings?.filterIsInstance<MetText>()?.firstOrNull { it.id == id && (it.to ?: Long.MAX_VALUE) >= now }

    /** A region's name from the shapes, else from its texts. */
    fun regionName(id: Int): String? =
        shown.avalanche.regions
            ?.firstOrNull { it.number == id }
            ?.name
            ?.ifEmpty { null }
            ?: avalancheTexts.firstOrNull { it.regionId == id }?.regionName?.ifEmpty { null }

    /** Every region the list, the shapes or the texts know: one the chosen day says nothing about is not left out. */
    fun regions(days: List<ForecastDay> = shown.avalanche.days): Set<Int> =
        buildSet {
            levelsOn(days, onDay, now)?.let { addAll(it.keys) }
            shown.avalanche.regions?.forEach { add(it.number) }
            avalancheTexts.forEach { text -> text.regionId?.let { add(it) } }
        }

    /** The sources whose words stand in what is read now: whose credit is given, and whose age is said. */
    val sources: List<Source>
        get() =
            when (val view = view) {
                is SheetView.One -> listOf(view.item.source)
                is SheetView.Here -> view.items.map { it.source }.distinct()
                SheetView.All -> Source.entries.filter { it != Source.WEATHER || shown.weather != null }
            }

    /** From when the part of [source] on screen is, where a newer could not be had; null for what is current. */
    fun oldSince(source: Source): Long? {
        val read = texts?.takeIf { view is SheetView.One && it.state == SourceState.OLD }
        if (read != null) return read.fetched
        return when (source) {
            Source.AVALANCHE -> shown.avalanche.fetched.takeIf { shown.avalanche.state == SourceState.OLD }
            Source.FLOOD -> shown.flood.fetched.takeIf { shown.flood.state == SourceState.OLD }
            Source.LANDSLIDE -> shown.landslide.fetched.takeIf { shown.landslide.state == SourceState.OLD }
            Source.WEATHER -> shown.weather?.fetched.takeIf { shown.weather?.state == SourceState.OLD }
        }
    }

    /**
     * Whether a source that is not available is only not here yet. MET's part is named by the list, so with none at all it
     * goes as the others' do.
     */
    fun coming(source: Source): Boolean =
        when (source) {
            Source.AVALANCHE -> shown.avalanche.pending
            Source.FLOOD -> shown.flood.pending
            Source.LANDSLIDE -> shown.landslide.pending
            Source.WEATHER -> shown.weather?.pending ?: shown.flood.pending
        }
}
