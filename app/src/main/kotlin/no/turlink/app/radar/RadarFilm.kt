package no.turlink.app.radar

import android.graphics.Bitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.IntBuffer

/** What is on show: the picture [from], and [share] of the way to the picture [to]. */
data class RadarFrame(
    val from: RadarTime,
    val to: RadarTime,
    val share: Float,
)

/** What the player asks of the film. */
interface RadarReel {
    fun show(wanted: RadarFrame)

    /**
     * Cuts these before they are to be shown. Done when every one that can be had is here, and says which those are. For a [round] a new
     * part (the map has moved) then waits for all of them, so that the hour goes on through it.
     */
    suspend fun ahead(
        urls: List<String>,
        round: Boolean,
    ): List<String>

    /** The round is over: a new part waits for nothing but what is on show. What has been cut stays. */
    fun settle()

    /** The round is over, and the cuts of pictures that are not among these are let go. */
    fun keep(urls: List<String>)
}

/**
 * The radar's pictures as they are drawn (R54): a port of `resources/js/radar/film.ts`. They are held as they came, and only the part the map
 * shows is cut out of each, once ([RadarCut]). What is on the map is one image: a picture, or two added up on the way from one to the next.
 * A new part (the map has moved) takes the old one's place when what is on show is cut from it, so that nothing is blank meanwhile.
 *
 * Cutting and painting are done beside the main thread, and a step that comes while the last is still painted is skipped: only the
 * newest wish waits. What is wanted may come late or never, so [draw] is told which picture there is most of on what it is given: only
 * that one may be spoken of. The image is painted over by the next, so [draw] has to have copied it when it returns.
 *
 * Everything is called on [scope]'s thread, which is the main one.
 */
class RadarFilm(
    private val scope: CoroutineScope,
    /** A picture as it is held, or null where it cannot be had. */
    private val source: suspend (url: String) -> RadarPicture?,
    private val draw: (image: Bitmap, part: Part, picture: RadarTime) -> Unit,
    working: CoroutineDispatcher = Dispatchers.Default,
) : RadarReel {
    /** Two cuts at a time leave a phone that records a walk most of its cores. */
    private val cutting = working.limitedParallelism(2)
    private val painting = working.limitedParallelism(1)

    private class Scene(
        val part: Part,
    ) {
        val cuts = HashMap<String, RadarCut>()
        val coming = HashMap<String, Job>()

        fun has(frame: RadarFrame) = frame.from.url in cuts && frame.to.url in cuts
    }

    /** The one on the map, and the one being cut to take its place. */
    private var scene: Scene? = null
    private var next: Scene? = null
    private var frame: RadarFrame? = null

    /** What is about to be shown: a new part takes the map when all of these are cut from it, so that a round goes on through it. */
    private var soon: List<String> = emptyList()

    /** Pictures that are broken further down than their head. They are not tried again at every step. */
    private val broken = HashSet<String>()

    /** One step is painted at a time; another was wished for meanwhile. */
    private var busy = false
    private var again = false

    /** Of the painting thread alone. */
    private val painter = RadarPainter()
    private var pixels = IntArray(0)
    private var image: Bitmap? = null

    /** The map shows [view]. What is cut for it is [around], so that a small move needs nothing new. */
    fun aim(
        view: Part,
        around: Part,
    ) {
        val latest = next ?: scene
        // Drawn smaller than it is, and the map has come so close that it need not be.
        if (latest != null && latest.part.holds(view) && scaleOf(latest.part) >= scaleOf(around) / FINER) return
        drop(next)
        next = Scene(around).also { made -> soon.forEach { need(made, it) } }
        paint()
    }

    override fun show(wanted: RadarFrame) {
        frame = wanted
        paint()
    }

    /** What is on show is drawn once more: the map has another style. */
    fun again() = paint()

    override suspend fun ahead(
        urls: List<String>,
        round: Boolean,
    ): List<String> {
        // While they are fetched a new part waits for none of them: what is on show is enough.
        soon = emptyList()
        cutNow(urls)
        // Not asked of the cuts: the map may have moved meanwhile, and they are made anew.
        val here = urls.filter { source(it) != null && it !in broken }
        if (round) {
            soon = here
            cutNow(here)
        }
        return here
    }

    private suspend fun cutNow(urls: List<String>) {
        (next ?: scene)?.let { where -> urls.mapNotNull { need(where, it) }.joinAll() }
    }

    override fun settle() {
        soon = emptyList()
        if (next != null) paint()
    }

    override fun keep(urls: List<String>) {
        for (where in listOfNotNull(next, scene)) {
            where.cuts.keys.retainAll(urls.toSet())
            (where.coming.keys - urls.toSet()).forEach { where.coming.remove(it)?.cancel() }
        }
        settle()
    }

    /** Nothing is on show any more, and nothing is held. */
    fun clear() {
        drop(scene)
        drop(next)
        scene = null
        next = null
        frame = null
        soon = emptyList()
        broken.clear()
        again = false
        // Some megabytes, which the thread that paints on them lets go of.
        scope.launch(painting) {
            image = null
            pixels = IntArray(0)
        }
    }

    private fun drop(old: Scene?) {
        old
            ?.coming
            ?.values
            ?.toList()
            ?.forEach { it.cancel() }
    }

    /** Has [url] cut for [where]; null when it is. */
    private fun need(
        where: Scene,
        url: String,
    ): Job? {
        if (url in where.cuts || url in broken) return null
        where.coming[url]?.let { return it }
        // Written down before it begins: a picture that cannot be had is told of at once.
        val coming = scope.launch(start = CoroutineStart.LAZY) { bring(where, url) }
        where.coming[url] = coming
        coming.start()
        return coming
    }

    private suspend fun bring(
        where: Scene,
        url: String,
    ) {
        val cut =
            try {
                source(url)?.let { withContext(cutting) { it.cut(where.part) } }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // A picture that is broken further down is one that cannot be had, and nothing here may take a recorded walk with it.
                broken += url
                null
            }
        where.coming.remove(url)
        if (where !== scene && where !== next) return
        if (cut != null) where.cuts[url] = cut
        val wanted = frame ?: return
        // The last that a new part waited for may be one that could not be had.
        if (where === next && where.has(wanted)) {
            paint()
        } else if (cut != null && (wanted.from.url == url || wanted.to.url == url)) {
            paint()
        }
    }

    private fun paint() {
        val wanted = frame ?: return
        next?.let { need(it, wanted) }
        scene?.let { need(it, wanted) }
        next?.takeIf { it.has(wanted) && soon.none { url -> url in it.coming } }?.let {
            drop(scene)
            scene = it
            next = null
        }
        val here = scene?.takeIf { it.has(wanted) } ?: return
        if (busy) {
            again = true
            return
        }
        busy = true
        val from = here.cuts.getValue(wanted.from.url)
        val to = here.cuts.getValue(wanted.to.url)
        scope.launch {
            val done =
                try {
                    withContext(painting) { painted(from, to, wanted.share) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // With no memory left for it a step is skipped: nothing here may take a recorded walk with it.
                    null
                }
            // Cleared meanwhile, or cut anew for another place: what was painted for that comes after it.
            if (done != null && frame != null && scene === here) draw(done, here.part, if (wanted.share < 0.5f) wanted.from else wanted.to)
            // Not before it has been drawn: the next is painted over it.
            busy = false
            if (again) {
                again = false
                paint()
            }
        }
    }

    private fun need(
        where: Scene,
        wanted: RadarFrame,
    ) {
        need(where, wanted.from.url)
        need(where, wanted.to.url)
    }

    /** The one image, which is made anew only when its size changes: a new one at each step would fill the memory until it is cleaned. */
    private fun painted(
        from: RadarCut,
        to: RadarCut,
        share: Float,
    ): Bitmap {
        val into =
            image?.takeIf { it.width == from.width && it.height == from.height }
                ?: Bitmap.createBitmap(from.width, from.height, Bitmap.Config.ARGB_8888).also {
                    image = it
                    pixels = IntArray(from.numbers.size)
                }
        painter.paint(from, to, share, pixels)
        into.copyPixelsFromBuffer(IntBuffer.wrap(pixels))
        return into
    }

    private companion object {
        /** A part that is made smaller is cut anew when it could be this much finer. */
        const val FINER = 1.4
    }
}
