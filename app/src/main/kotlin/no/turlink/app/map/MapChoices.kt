package no.turlink.app.map

import no.turlink.app.recording.DeviceSettings
import no.turlink.app.recording.MapLayer
import org.json.JSONObject

/**
 * What is pressed in the layers panel, under the account's keys (`settings.map`, "The map's choices" of `docs/app-api.md`). The web's
 * `tracks` is not among them: the app's "My tracks" is chosen trip by trip (D48).
 */
object MapChoices {
    private class Choice(
        val key: String,
        val read: (DeviceSettings) -> Any,
        /** [DeviceSettings] with the value, or unchanged when the value is not one this app knows. */
        val write: DeviceSettings.(Any) -> DeviceSettings,
    )

    private fun flag(
        key: String,
        read: (DeviceSettings) -> Boolean,
        write: DeviceSettings.(Boolean) -> DeviceSettings,
    ) = Choice(key, read) { value -> if (value is Boolean) write(value) else this }

    private val CHOICES =
        listOf(
            Choice("layer", { it.layer.wire }) { value ->
                MapLayer.entries.firstOrNull { it.wire == value }?.let { copy(layer = it) } ?: this
            },
            flag("heat", DeviceSettings::heat) { copy(heat = it) },
            flag("heat_friends", DeviceSettings::heatFriends) { copy(heatFriends = it) },
            flag("routes", DeviceSettings::routes) { copy(routes = it) },
            flag("paths", DeviceSettings::paths) { copy(paths = it) },
            flag("contours", DeviceSettings::contours) { copy(contours = it) },
            flag("huts", DeviceSettings::huts) { copy(huts = it) },
            flag("peaks", DeviceSettings::peaks) { copy(peaks = it) },
            flag("avalanche", DeviceSettings::avalanche) { copy(avalanche = it) },
            flag("flood", DeviceSettings::flood) { copy(flood = it) },
            flag("landslide", DeviceSettings::landslide) { copy(landslide = it) },
        )

    private val MapLayer.wire: String get() = name.lowercase()

    /** The choices that differ between [before] and [after]: what a press chose. */
    fun pressed(
        before: DeviceSettings,
        after: DeviceSettings,
    ): Map<String, Any> = CHOICES.filter { it.read(before) != it.read(after) }.associate { it.key to it.read(after) }

    /** What [settings] has under [keys]. */
    fun under(
        keys: Set<String>,
        settings: DeviceSettings,
    ): Map<String, Any> = CHOICES.filter { it.key in keys }.associate { it.key to it.read(settings) }

    /** [settings] with [choices]; a key or a value this app does not know is left alone. */
    fun apply(
        settings: DeviceSettings,
        choices: Map<String, Any>,
    ): DeviceSettings = CHOICES.fold(settings) { now, choice -> choices[choice.key]?.let { choice.write(now, it) } ?: now }

    /** `settings.map` of a `GET me` answer; empty when the account has chosen nothing, or the answer is not one. */
    fun of(body: JSONObject?): Map<String, Any> = read(body?.optJSONObject("settings")?.optJSONObject("map"))

    /** A JSON object of choices as a map. */
    fun read(json: JSONObject?): Map<String, Any> =
        json
            ?.keys()
            ?.asSequence()
            ?.associateWith { json.get(it) }
            .orEmpty()
}
