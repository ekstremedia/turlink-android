package no.turlink.app.ui.settings

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import no.turlink.app.BuildConfig
import no.turlink.app.i18n.AppLocale
import no.turlink.app.sync.ApiCaller
import no.turlink.app.sync.Reply
import org.json.JSONArray
import org.json.JSONException

/** One dated public update, in the language chosen in Settings. */
internal data class Release(
    val date: String,
    val platform: String,
    val version: String,
    val notes: List<String>,
)

/** GET /api/changelog/{locale} carries neither the account nor any part of a walk. */
internal suspend fun publicReleases(language: AppLocale): List<Release>? =
    withContext(Dispatchers.IO) {
        val api = ApiCaller(BuildConfig.API_BASE_URL, BuildConfig.VERSION_NAME, Dispatchers.IO)
        releases(api.call("GET", "/changelog/${language.tag}", token = null))
    }

/** An unreadable reply offers retry. Only an explicit empty list means there is nothing to show. */
internal fun releases(reply: Reply): List<Release>? {
    if (reply.status != 200) return null
    val items = reply.body?.optJSONArray("releases") ?: return null
    return try {
        List(items.length()) { index ->
            val entry = items.getJSONObject(index)
            val notes: JSONArray = entry.getJSONArray("notes")
            Release(
                entry.getString("date"),
                entry.getString("platform"),
                entry.getString("version"),
                List(notes.length()) { notes.getString(it) },
            )
        }
    } catch (_: JSONException) {
        null
    }
}
