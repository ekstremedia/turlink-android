package no.turlink.app.contributions

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import no.turlink.app.R
import no.turlink.app.contributions.editor.WalkEditorState
import no.turlink.app.recording.Owner
import no.turlink.app.recording.RecordingGraph
import org.json.JSONObject

/** Keep the active visit over rotation, without putting a private draft in saved state. */
internal class ContributionModel(
    private val application: Application,
) : AndroidViewModel(application) {
    var session by mutableStateOf<ContributionSession?>(null)
        private set

    fun start(
        owner: Owner,
        id: String?,
        edit: Boolean,
    ) {
        close()
        session =
            ContributionSession(
                owner,
                id,
                edit,
                WalkAccount(RecordingGraph.get(application), owner),
                viewModelScope,
            ).also { it.load() }
    }

    fun close() {
        session?.cancel()
        session = null
    }
}

/** The status of the latest version may differ from the one still publicly visible. */
internal data class Suggestion(
    val id: String,
    val revision: Long,
    val title: String,
    val status: String,
    val reason: String?,
    val published: Boolean,
)

/** A single visit. Only one request that changes account state can be in flight. */
internal class ContributionSession(
    val owner: Owner,
    val id: String?,
    val edit: Boolean,
    val api: WalkAccount,
    private val scope: CoroutineScope,
) {
    var walk by mutableStateOf<SavedWalk?>(null)
        private set
    var hideEndsM by mutableIntStateOf(0)
        private set
    var source by mutableStateOf<Publication?>(null)
        private set
    var draft by mutableStateOf<Draft?>(null)
    var page by mutableIntStateOf(0)
    var listings by mutableStateOf<List<Suggestion>?>(null)
        private set
    var waiting by mutableStateOf(false)
        private set
    var sent by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<Int?>(null)
    var crossing by mutableStateOf(false)
    private var terms = ""
    private var job: Job? = null

    val editor = WalkEditorState(scope)

    fun cancel() {
        editor.cancel()
        job?.cancel()
    }

    private fun runAction(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        job =
            scope.launch {
                try {
                    action()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: UnavailableWalk) {
                    waiting = false
                    error = if (failure.gone) R.string.map_error_trip_gone else R.string.map_error_upload_failed
                } catch (_: HiddenLocation) {
                    error = R.string.contribute_hidden
                } catch (_: CrossesZone) {
                    crossing = true
                } catch (failure: ContributionFailure) {
                    error =
                        when (failure.status) {
                            409, 412 -> R.string.contribute_conflict
                            422, 413 -> R.string.contribute_invalid
                            429 -> R.string.contribute_limit
                            403 -> R.string.contribute_closed
                            else -> if (page == 3) R.string.contribute_unknown else R.string.contribute_failed
                        }
                } catch (_: Exception) {
                    error = R.string.contribute_failed
                } finally {
                    busy = false
                }
            }
    }

    fun load(upload: Boolean = false) =
        runAction {
            if (id == null || sent) {
                refresh()
                return@runAction
            }
            if (upload) api.upload(id)
            waiting = api.needsUpload(id)
            if (waiting) return@runAction
            if (!edit) {
                val info = api.request("GET", "contributed-routes?for_submission=1")
                if (!info.getBoolean("open")) throw ContributionFailure(403)
                // Only offer consent to the version whose wording ships with this build.
                terms = info.getString("terms")
                if (terms != "2026-12-26-v2") throw ContributionFailure(409)
            }
            val loaded = api.load(id)
            // Both editors need the current account margin, including changes made on another device.
            val hide = api.request("GET", "me").getJSONObject("settings").getInt("share_hide_ends_m")
            require(hide in 0..2000)
            hideEndsM = hide
            if (!edit) {
                if (loaded.points.size < 2) {
                    error = R.string.contribute_short
                    return@runAction
                }
                val version = withContext(Dispatchers.Default) { Publication(loaded, hide) }
                source = version
                draft = version.initial()
                page = 0
            }
            walk = loaded
        }

    fun submit(
        locale: String,
        allowCrossing: Boolean = false,
    ) {
        val version = source ?: return
        val choice = draft ?: return
        if (page != 3 || sent) return
        crossing = false
        runAction {
            val body =
                withContext(Dispatchers.Default) {
                    if (choice.photos.isNotEmpty()) {
                        val album = api.request("GET", "route-photos/for/trip/${version.walk.id}")
                        version.checkAlbum(choice.photos, albumPhotos(album))
                    }
                    val zones = api.zones()
                    val json = version.body(choice, terms, locale, zones)
                    if (!allowCrossing && version.crosses(choice.cut, zones)) throw CrossesZone()
                    json
                }
            val reply = api.request("POST", "contributed-routes", body)
            if (reply.opt("id") !is String) throw ContributionFailure(0)
            sent = true
            draft = null
            source = null
            walk = null
            page = 0
        }
    }

    private suspend fun refresh() {
        val answer = api.request("GET", "contributed-routes")
        listings =
            withContext(Dispatchers.Default) {
                answer.getJSONArray("routes").objects().map {
                    Suggestion(
                        it.getString("id"),
                        it.getLong("revision"),
                        it.getString("title"),
                        it.getString("status"),
                        it.opt("reason") as? String,
                        it.getBoolean("published"),
                    )
                }
            }
    }

    fun withdraw(item: Suggestion) =
        runAction {
            api.request("POST", "contributed-routes/${item.id}/withdraw", JSONObject().put("revision", item.revision))
            listings = null
            refresh()
        }
}
