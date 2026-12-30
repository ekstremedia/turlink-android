package no.turlink.app.map

import android.content.Context
import kotlinx.coroutines.suspendCancellableCoroutine
import no.turlink.app.BuildConfig
import no.turlink.app.network.ApiEndpoint
import no.turlink.app.recording.MapLayer
import org.maplibre.android.offline.OfflineManager
import kotlin.coroutines.resume

/** The style the map is given and whether it is the local stand-in for the server's. */
data class StyleChoice(
    val json: String,
    val fallback: Boolean,
)

/**
 * Which style the map draws. When the server's cannot be read (no network at the start, the server down) the map is given a **local
 * empty style**: a plain background and no source, so that nothing is fetched, but the line, the dot, the zones
 * and the camera all work. Whether to keep the last style that was read is the person's to decide (D24, open question).
 */
object MapStyles {
    /** Where the site has the map's letters, as both of its styles name it. */
    private const val LETTERS = "/map/glyphs/{fontstack}/{range}.pbf"

    /**
     * It names one address, the letters' own, though nothing is written on it and so nothing is asked for. MapLibre (13.8.0) puts a new style's
     * layers on before it takes that style's address for letters, and until then goes by the last style's. A tile that was quick enough asked
     * for its letters at no address, which is never answered and never asked again: every name in that lettering was gone, and with it
     * whatever shares a source with one, until the map was made anew.
     */
    private fun empty(siteRoot: String) =
        """{"version":8,"name":"TurLink offline","glyphs":"${siteRoot.trimEnd('/')}$LETTERS","sources":{},"layers":[""" +
            """{"id":"background","type":"background","paint":{"background-color":"#e6ebe4"}}]}"""

    /** Whether [url] is that of a file of letters, without which the names on the map are not written. */
    fun isLetters(url: String): Boolean = LETTERS.substringBefore('{') in url

    fun choose(
        loaded: String?,
        siteRoot: String = ApiEndpoint.siteRoot(BuildConfig.API_BASE_URL),
    ): StyleChoice = if (loaded != null) StyleChoice(loaded, false) else StyleChoice(empty(siteRoot), true)
}

/** The device's tile cache, as far as [CacheGuard] needs it. Each call says whether it worked when it is done. */
interface TileCache {
    fun clear(done: (Boolean) -> Unit)

    fun limit(
        bytes: Long,
        done: (Boolean) -> Unit,
    )
}

/**
 * Keeps Esri's photographs out of the device's tile cache ("Nothing from other hosts"; the satellite layer's tiles are never kept
 * offline). **The order is the rule**: the cache is emptied and set to nothing, and only when both have answered the satellite style
 * is set ([prepare] returns); leaving the layer empties it again before the cache may grow, so no photograph outlives the layer.
 */
class CacheGuard(
    private val cache: TileCache,
    private val defaultBytes: Long,
) {
    /** The layer the cache was last prepared for, if any. */
    var current: MapLayer? = null
        private set

    /** True when the cache is ready for [layer]. False for the satellite layer means: do not load its style. */
    suspend fun prepare(layer: MapLayer): Boolean {
        val leaving = current == MapLayer.SATELLITE && layer != MapLayer.SATELLITE
        current = layer
        return if (layer == MapLayer.SATELLITE) {
            await(cache::clear) && await { done -> cache.limit(0, done) }
        } else {
            // The outdoor layer works without the clean-up, so a failure of it does not stop the map.
            if (leaving) await(cache::clear)
            await { done -> cache.limit(defaultBytes, done) }
            true
        }
    }

    private suspend fun await(start: ((Boolean) -> Unit) -> Unit): Boolean =
        suspendCancellableCoroutine { continuation -> start { ok -> if (continuation.isActive) continuation.resume(ok) } }
}

/** MapLibre's ambient cache as a [TileCache]. */
fun offlineTileCache(context: Context): TileCache =
    object : TileCache {
        private val manager get() = OfflineManager.getInstance(context.applicationContext)

        private fun callback(done: (Boolean) -> Unit) =
            object : OfflineManager.FileSourceCallback {
                override fun onSuccess() = done(true)

                override fun onError(message: String) = done(false)
            }

        override fun clear(done: (Boolean) -> Unit) = manager.clearAmbientCache(callback(done))

        override fun limit(
            bytes: Long,
            done: (Boolean) -> Unit,
        ) = manager.setMaximumAmbientCacheSize(bytes, callback(done))
    }

/** The default size of the ambient cache (MapLibre's own default). */
const val DEFAULT_CACHE_BYTES = 50L * 1024 * 1024
