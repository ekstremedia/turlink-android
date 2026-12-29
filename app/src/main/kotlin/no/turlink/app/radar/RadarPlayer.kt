package no.turlink.app.radar

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** What is to be on show, as the strip has it. */
data class RadarPlaying(
    /** The picture there is to be most of. */
    val picture: RadarTime,
    /** Where the handle is, as a time: between two pictures on the way from one to the other. */
    val at: Long,
    /** The oldest and the newest of the hour that is shown or played. */
    val from: Long,
    val to: Long,
    val playing: Boolean,
    /** The hour's pictures are on their way, for a person who played it or picked one. */
    val fetching: Boolean,
)

/**
 * Which of the hour's pictures is to be on show (R54): the newest, one a person has picked, or the hour played through. A port of
 * `resources/js/radar/player.ts`. One picture goes over into the next, and the newest rests a moment before a new round. A round is played
 * with the pictures it began with: what comes meanwhile joins at the next. Where the phone has its animations removed ([still]) a
 * picture takes the other's place at once. A picture that cannot be had is a hole in the hour, and one that was picked gives way to the
 * newest, which is always here. What is on the map is the film's to say.
 */
class RadarPlayer(
    private val scope: CoroutineScope,
    private val film: RadarReel,
    /** Waits for the screen's next frame, and says when that is, in ns. */
    private val frame: suspend () -> Long,
    private val still: () -> Boolean,
    /** Hears what is to be on show, frame by frame. */
    private val tell: (RadarPlaying) -> Unit,
    /** What a person asked for could not be fetched. */
    private val lost: () -> Unit = {},
) {
    private var pictures: List<RadarTime> = emptyList()

    /** What came while a round is played. */
    private var coming: List<RadarTime>? = null

    /** The picture that was picked; null is the newest, also when a newer one comes. */
    private var held: RadarTime? = null
    private var playing = false
    private var fetching = false

    /** The last that was to be on show. */
    private var shown: RadarTime? = null

    /** What is on its way. Whatever begins stops it. */
    private var job: Job? = null

    /** The hour as it is now, oldest first. A newer picture takes the place of the newest that is on show. */
    fun list(next: List<RadarTime>) {
        if (playing) {
            coming = next
            return
        }
        coming = null
        pictures = next
        val newest = next.lastOrNull() ?: return
        val picked = held
        val from = shown
        when {
            picked != null -> hold(picked)
            from == null || from.url == newest.url -> put(newest)
            else ->
                begin {
                    pass(from, newest)
                    // It alone from here on: the one before it may be nowhere to be had when the map moves.
                    put(newest)
                    film.keep(listOf(newest.url))
                }
        }
    }

    /** Plays the hour: [once] to the newest, by itself, or round and round, because somebody asked. */
    fun play(once: Boolean = false) {
        val from = shown ?: return
        if (pictures.size < 2) return
        held = null
        playing = true
        begin { rounds(from, once) }
    }

    /** Stops at the picture there is most of. */
    fun pause() {
        stopWhatIs()
        playing = false
        join()
        shown?.let(::hold)
        film.settle()
    }

    /**
     * Shows the picture of [time]; where the hour has a hole there, the first past it, the way the handle was moved. A time that has
     * gone out of the hour meanwhile is its oldest.
     */
    fun pick(time: Long) {
        join()
        val found =
            pictures.find { it.at == time }
                ?: (if (time > (shown?.at ?: 0)) pictures.find { it.at > time } else pictures.findLast { it.at < time })
                ?: (if (time > (shown?.at ?: 0)) pictures.lastOrNull() else pictures.firstOrNull())
                ?: return
        playing = false
        held = found.takeIf { it != pictures.last() }
        begin {
            val here = fetched(found, round = false)
            if (shown != found || found.url in here) {
                shown?.let(::put)
            } else {
                rest()
                lost()
            }
        }
    }

    /** The newest, and nothing else held. */
    fun rest() {
        stopWhatIs()
        playing = false
        held = null
        join()
        val newest = pictures.lastOrNull() ?: return
        put(newest)
        film.keep(listOf(newest.url))
    }

    /** Nothing is on show any more. */
    fun stop() {
        stopWhatIs()
        playing = false
        held = null
        shown = null
        coming = null
        pictures = emptyList()
    }

    private fun stopWhatIs() {
        fetching = false
        job?.cancel()
        job = null
    }

    /** From here on [what] is what happens, at once as far as it need not wait. */
    private fun begin(what: suspend () -> Unit) {
        stopWhatIs()
        val begun = scope.launch(start = CoroutineStart.LAZY) { what() }
        job = begun
        begun.start()
    }

    private suspend fun rounds(
        from: RadarTime,
        once: Boolean,
    ) {
        var hour = round(from, once) ?: return
        var at = hour.indexOfFirst { it.url == from.url }
        if (at < 0 || at == hour.lastIndex) {
            pass(from, hour.first())
            at = 0
        }
        while (true) {
            while (at < hour.lastIndex) {
                pass(hour[at], hour[at + 1])
                at++
            }
            if (once) break
            val last = hour[at]
            delay(REST_MS)
            if (coming != null) {
                join()
                hour = round(last, once = false) ?: return
            }
            pass(last, hour.first())
            at = 0
        }
        rest()
    }

    /** What is played: the hour without what could not be fetched. Null when that is nothing to play. */
    private suspend fun round(
        at: RadarTime,
        once: Boolean,
    ): List<RadarTime>? {
        val here = fetched(at, round = true).toSet()
        val some = pictures.filter { it.url in here }
        if (some.size > 1) return some
        rest()
        if (!once) lost()
        return null
    }

    /** Fetches the hour with [picture] on show. The addresses of what could be had. */
    private suspend fun fetched(
        picture: RadarTime,
        round: Boolean,
    ): List<String> {
        fetching = true
        put(picture)
        val here = film.ahead(pictures.map { it.url }, round)
        fetching = false
        return here
    }

    private suspend fun pass(
        from: RadarTime,
        to: RadarTime,
    ) {
        val ms = if (still()) STILL_MS else STEP_MS
        val since = frame()
        do {
            val share = min(1f, (frame() - since) / NS_IN_MS / ms)
            show(from, to, share)
        } while (share < 1f)
    }

    private fun show(
        from: RadarTime,
        to: RadarTime,
        share: Float,
    ) {
        val part = if (still()) share.roundToInt().toFloat() else share
        val most = if (part < 0.5f) from else to
        shown = most
        film.show(RadarFrame(from, to, part))
        tell(
            RadarPlaying(
                picture = most,
                at = from.at + ((to.at - from.at) * part.toDouble()).roundToLong(),
                from = pictures.first().at,
                to = pictures.last().at,
                playing = playing,
                fetching = fetching,
            ),
        )
    }

    private fun put(picture: RadarTime) = show(picture, picture, 0f)

    /** Stays at a picture. One that is no longer of the hour gives way to the oldest that is. */
    private fun hold(picture: RadarTime) {
        val there = pictures.find { it.url == picture.url } ?: pictures.find { it.at >= picture.at } ?: pictures.last()
        held = there.takeIf { it != pictures.last() }
        put(there)
    }

    private fun join() {
        pictures = coming ?: return
        coming = null
    }

    internal companion object {
        /** From one picture to the next, and the newest's rest. */
        const val STEP_MS = 300L
        const val REST_MS = 1000L

        /** With no passage between them each picture stands longer. */
        const val STILL_MS = 500L
        private const val NS_IN_MS = 1e6f
    }
}
