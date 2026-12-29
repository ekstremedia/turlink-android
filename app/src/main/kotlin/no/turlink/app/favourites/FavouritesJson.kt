package no.turlink.app.favourites

import no.turlink.app.routes.RouteNotice
import no.turlink.app.routes.RoutesJson
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.Instant
import java.time.format.DateTimeParseException

/**
 * Reads what the favourites routes answer (`docs/app-api.md`, "Favourite routes"), and writes and reads what the phone keeps of a
 * guest's, which has the same shape with each entry's own notice. As [RoutesJson], an answer of another shape is null and not used at
 * all: half a list would be told as a whole one, and a favourite left out of it would look removed.
 */
object FavouritesJson {
    /** `GET favourites`. */
    data class Listed(
        val favourites: List<Favourite>,
        val notice: RouteNotice?,
    )

    /** `PUT favourites/{id}`. */
    data class Saved(
        val favourite: Favourite,
        val notice: RouteNotice?,
    )

    fun list(json: JSONObject?): Listed? {
        val rows = json?.optJSONArray("favourites") ?: return null
        val favourites = (0 until rows.length()).map { entry(rows.optJSONObject(it)) ?: return null }
        return Listed(favourites, RoutesJson.noticeOf(json.optJSONObject("notice")))
    }

    fun saved(json: JSONObject?): Saved? {
        val favourite = entry(json?.optJSONObject("favourite")) ?: return null
        return Saved(favourite, RoutesJson.noticeOf(json?.optJSONObject("notice")))
    }

    /** `POST favourites`: the ids as sent that were not saved, as the catalogue shows nothing of them. */
    fun gone(json: JSONObject?): List<String>? {
        val ids = json?.optJSONArray("gone") ?: return null
        return (0 until ids.length()).map { ids.opt(it) as? String ?: return null }
    }

    /** What the phone keeps of a guest's [favourites]. */
    fun write(favourites: List<Favourite>): String = JSONArray(favourites.map(::write)).toString()

    /** What the phone kept. An entry that cannot be read is left out, and so is everything when it is no list at all. */
    fun read(text: String?): List<Favourite> {
        val rows =
            try {
                JSONArray(text ?: return emptyList())
            } catch (_: JSONException) {
                return emptyList()
            }
        return (0 until rows.length()).mapNotNull { entry(rows.optJSONObject(it)) }
    }

    private fun write(favourite: Favourite): JSONObject =
        JSONObject()
            .put("id", favourite.id)
            .put("saved_at", Instant.ofEpochMilli(favourite.savedAtMs).toString())
            .putOpt("result", favourite.result?.let { RoutesJson.write(it).put("drawing", drawing(favourite.drawing)) })
            .apply { if (favourite.gone) put("gone", true) }
            .putOpt("name", favourite.name)
            .putOpt("number", favourite.number)
            .putOpt("notice", favourite.notice?.let(RoutesJson::write))

    private fun drawing(lines: List<List<Double>>) = JSONArray(lines.map { JSONArray(it) })

    private fun entry(json: JSONObject?): Favourite? {
        val id = json?.opt("id") as? String ?: return null
        val savedAt = time(json.opt("saved_at") as? String) ?: return null
        val gone = json.optBoolean("gone", false)
        val row = json.optJSONObject("result")
        val result = row?.let { RoutesJson.summaryOf(it) ?: return null }
        val drawing = row?.let { RoutesJson.drawingOf(it) ?: return null }.orEmpty()
        // One that can be opened has to say what it is.
        if (!gone && result == null) return null
        return Favourite(
            id = id,
            savedAtMs = savedAt,
            result = result,
            drawing = drawing,
            gone = gone,
            name = json.opt("name") as? String,
            number = json.opt("number") as? String,
            notice = RoutesJson.noticeOf(json.optJSONObject("notice")),
        )
    }

    private fun time(text: String?): Long? =
        try {
            text?.let { Instant.parse(it).toEpochMilli() }
        } catch (_: DateTimeParseException) {
            null
        }
}
