package no.turlink.app.warnings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import no.turlink.app.sync.Reply
import org.json.JSONException
import org.json.JSONObject
import java.net.HttpURLConnection
import kotlin.math.max

/** How often the list is read while the map is in front. */
internal const val EVERY_MS = 5 * 60_000L

/** A list this old is not current, and says nothing by being empty: warnings may have been issued since. */
internal const val STALE_MS = 3 * EVERY_MS

/** How often the clock is looked at, for a new day and for one that has run out. */
internal const val TICK_MS = 60_000L

/** The least the list is left alone after a `429`. */
private const val HELD_MS = 60_000L

/** A request this old that a walk's wake-up still finds out is given up and made anew. */
private const val GIVE_UP_MS = 60_000L

private const val NOT_FOUND = HttpURLConnection.HTTP_NOT_FOUND
private const val NOT_MODIFIED = HttpURLConnection.HTTP_NOT_MODIFIED
private const val TOO_MANY = 429

/**
 * Asks our own server for the warnings of the whole country and keeps them in memory while the process lives, and through a
 * walk on the phone too: a port of `resources/js/warnings/client.ts` (map-screen R52). The phone never asks NVE or MET.
 *
 * What it promises (`docs/app-api.md`, "Warnings"):
 * - the requests are the same for every place: none names one, and none is made, held back or changed by where the map looks,
 *   which route is previewed, a hidden zone or which switches are on. That is why this class is told none of it;
 * - nothing is asked before the first [need], and from then on only while the map is in front ([use]) or a walk is on
 *   ([walk]): the list at once, every five minutes, again when it comes to the front and when the network is back ([online]).
 *   What has run out and which day it is are looked at first, so that yesterday is not shown as today while an answer is on
 *   its way, nor a list from hours ago as current: past [STALE_MS] what it holds is old, and an empty flood or landslide list
 *   is not available;
 * - after a `404` for shapes the list is read once more past the cache. The same hash again, or a second failure, and those
 *   areas are not available: it never loops, and a hash that answered `404` is not asked for again. Shapes that failed
 *   otherwise are asked for again with the next look;
 * - a list that cannot be had leaves the last one, said to be old, until its warnings run out. An old answer with nothing left
 *   in it is not available, never "nothing is warned";
 * - a `404` for the list means that the site has the warnings off ([WarningsSite.OFF]): nothing more is asked, but for the
 *   list once when the map next comes to the front or a walk starts, since the process may live for days.
 *
 * **Kept through a walk** (R52, "Kept through a walk"), for as long as a [walk] is on:
 * - the list, its shapes and the whole warnings of every source that has something that holds are written to [store]. The
 *   whole warnings are asked for too, in the app's [language], each time a source's `fetched` changes, and again at the next
 *   look where one did not come. After a change of language the copy keeps the old one's, marked as such, until the new
 *   ones have come;
 * - with no list and none to be had, the copy is taken, as old: it is never written back, and never `ok`;
 * - a newer answer with no walk on removes it, and so does a list in which nothing holds any more and the site's `404`.
 *
 * The phone sleeps between two positions and a coroutine's timer sleeps with it, so whoever has the walk says when it woke
 * ([beat]). This class keeps nothing awake and starts nothing. Nothing is logged. Everything is called on [scope]'s thread,
 * which is the main one; answers are read on [parsing], and [store] works on a thread of its own.
 */
class WarningsClient(
    private val scope: CoroutineScope,
    private val api: WarningsApi,
    /** Whether the phone has a network, now and each time it changes. */
    private val online: Flow<Boolean> = emptyFlow(),
    /** The time of day, ms since the epoch: which day it is in Norway and what has run out. */
    private val now: () -> Long = System::currentTimeMillis,
    /** A clock that never jumps and counts sleep: how old an answer is. */
    private val elapsed: () -> Long = now,
    private val parsing: CoroutineDispatcher = Dispatchers.Default,
    private val store: WarningStore = NoWarningStore,
    /** The sources' language of the app now: of the whole warnings that are kept. */
    private val language: () -> WarningLanguage = { WarningLanguage.NB },
) {
    /** The list as it was answered, and what may be done with it without asking. */
    private class Listed(
        val list: WarningList,
        val etag: String?,
        val maxAgeMs: Long,
        /** When the request that got or confirmed it left. */
        val received: Long,
        /** The answer itself, to keep; null for one that was taken from the kept copy. */
        val raw: JSONObject?,
    )

    private sealed interface Answer {
        class Got(
            val listed: Listed,
        ) : Answer

        data object Off : Answer

        data object Failed : Answer
    }

    /** The shapes of one source, of the hash they were asked by. */
    private class Held(
        val hash: String,
        /** The answer itself, to keep. */
        val json: String,
        val regions: List<Region>? = null,
        val outlines: Map<String, Area>? = null,
    )

    /** The whole warnings last answered, and the `fetched` of the list they were asked under. */
    private class Whole(
        val body: JSONObject,
        val etag: String?,
        val listed: Long?,
        val expires: Long,
    )

    /** A walk's request for whole warnings that is out, and when it left. */
    private class Ask(
        val job: Job,
        val since: Long,
    )

    private var wanted = false
    private var front = false
    private var site = WarningsSite.UNKNOWN

    /** The site said off, and the list is being asked for once more. */
    private var retrying = false
    private var listed: Listed? = null
    private var failed = false

    /** When the list was last asked for; null to ask at the next look. */
    private var checked: Long? = null
    private var holdUntil = 0L
    private val held = HashMap<Source, Held>()

    /** Hashes whose shapes are not there to be had: the server answered `404`. */
    private val dead = HashSet<String>()

    /** Sources whose shapes are on their way. */
    private val pending = HashSet<Source>()
    private val wholes = HashMap<Pair<Source, WarningLanguage>, Whole>()

    /** Counts the questions for whole warnings. */
    private var questions = 0L

    /** Which question the answer last taken was to, so that an older one that comes after it changes nothing. */
    private val answered = HashMap<Pair<Source, WarningLanguage>, Long>()

    /** How many walks are on: a recording and a followed route can both be. */
    private var walks = 0

    /** The sources whose whole warnings are asked for on a walk's account this moment. */
    private val asking = HashMap<Source, Ask>()

    /** One at a time, in the order they were asked, so that a removal is never overtaken by an older write. */
    private val storing = Mutex()

    private var watching: Job? = null
    private var reading: Job? = null
    private var busy = false

    /** The network came back while a read was out, which may have left on the dead one. */
    private var again = false

    /** Counts the stops, so that a read that was given up does not tidy up after a newer one. */
    private var turn = 0

    private val mutableShown = MutableStateFlow(make())

    /** What the screens read. */
    val shown: StateFlow<ShownWarnings> = mutableShown.asStateFlow()

    private val walking get() = walks > 0

    private val running get() = (site != WarningsSite.OFF || retrying) && (walking || (wanted && front))

    /**
     * Something needs the warnings: a layer is on, the map stopped at zoom 8 or closer or a route is previewed (a walk says
     * so with [walk]). From now on they are asked for while the map is in front. Said again, it looks at the
     * clock, which the day row does when it is put up.
     */
    fun need() {
        val first = !wanted
        wanted = true
        if (first) settle() else publish()
    }

    /** Whether the map is in front of the person. */
    fun use(inFront: Boolean) {
        if (front == inFront) return
        front = inFront
        if (inFront) askAgain()
        val before = watching
        settle()
        // A walk may have kept it running meanwhile: the map is seen again all the same.
        if (inFront && before != null && watching === before) seen()
    }

    /**
     * A walk is on for as long as this is suspended: recorded, paused too, or a route followed. The warnings are then asked
     * for whatever is in front, and kept on the phone. It is itself a [need].
     */
    suspend fun walk(): Nothing {
        walks++
        try {
            // On the client's own scope: nothing that goes wrong here reaches whoever records the walk.
            scope.launch {
                if (!walking) return@launch
                wanted = true
                askAgain()
                settle()
                save()
                if (!busy) readTexts()
            }
            awaitCancellation()
        } finally {
            walks--
            scope.launch { settle() }
        }
    }

    /**
     * The walk's own wake-up, a position: with the phone asleep in between, the timer of [running] stands still. It asks only
     * when the list is due, so it may be said as often as positions come. A request that is over a minute old is given up and
     * made anew: one that hung as the phone fell asleep is slow to time out, for OkHttp's clock sleeps too.
     */
    fun beat() {
        if (!walking || !running) return
        val hung = readHung() || asking.values.any(::hung)
        if (!hung && (busy || !due() || elapsed() < holdUntil)) return
        scope.launch {
            val texts = asking.values.filter(::hung)
            texts.forEach { it.job.cancel() }
            if (readHung()) abandon()
            catchUp(due())
            if (texts.isNotEmpty() && !busy) readTexts()
        }
    }

    private fun readHung() = busy && checked.let { it != null && elapsed() - it >= GIVE_UP_MS }

    private fun hung(ask: Ask) = ask.job.isActive && elapsed() - ask.since >= GIVE_UP_MS

    /** The whole avalanche warnings in [language], asked for at each opening. */
    suspend fun avalancheTexts(language: WarningLanguage): Texts<AvalancheText> =
        texts(Source.AVALANCHE, language, WarningRead::avalancheTexts)

    /** The whole warnings of [hazard], which is [Source.FLOOD] or [Source.LANDSLIDE]. */
    suspend fun hazardTexts(
        hazard: Source,
        language: WarningLanguage,
    ): Texts<HazardText> {
        require(hazard == Source.FLOOD || hazard == Source.LANDSLIDE) { "$hazard has no hazard texts" }
        return texts(hazard, language, WarningRead::hazardTexts)
    }

    /** MET's whole warnings in [language]. */
    suspend fun metTexts(language: WarningLanguage): Texts<MetText> = texts(Source.WEATHER, language, WarningRead::metTexts)

    private fun settle() {
        if (!running) return stop()
        if (watching != null) return
        watching =
            scope.launch {
                launch {
                    try {
                        online
                            .distinctUntilChanged()
                            .drop(1)
                            .filter { it }
                            .collect { seen(networkBack = true) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        // No more word of the network. The clock below must go on being looked at all the same.
                    }
                }
                while (true) {
                    delay(TICK_MS)
                    catchUp(due())
                }
            }
        seen()
    }

    /** Asks no more and no timer runs. What was answered is kept. */
    private fun stop() {
        unwatch()
        stopAsking()
        abandon()
    }

    private fun unwatch() {
        watching?.cancel()
        watching = null
    }

    /** Off it stays, and is left alone until the map or a walk asks again ([askAgain]). */
    private fun stayOff() {
        retrying = false
        unwatch()
    }

    /** Gives up the read that is out, if one is: what was on its way is asked for again at the next look. */
    private fun abandon() {
        turn++
        again = false
        if (!busy) return
        reading?.cancel()
        checked = null
        busy = false
        pending.clear()
    }

    private fun due() = checked.let { it == null || elapsed() - it >= EVERY_MS }

    private fun stopAsking() {
        asking.values.forEach { it.job.cancel() }
        asking.clear()
    }

    /** The map is seen again or a walk starts: a list that was said to be off is asked for once more. */
    private fun askAgain() {
        if (site != WarningsSite.OFF) return
        retrying = true
        checked = null
    }

    /** The map is seen again, or the network is back. */
    private fun seen(networkBack: Boolean = false) {
        if (networkBack && busy) again = true
        catchUp(due() || failed || Source.entries.any { missing(it) != null })
        // Texts that did not come are asked for again. A read that is out asks for them itself.
        if (!busy) readTexts()
    }

    /** Asks, if there is reason to, and shows what is so at this moment without waiting for the answer. */
    private fun catchUp(ask: Boolean) {
        if (ask && !busy && elapsed() >= holdUntil) read() else publish()
    }

    private fun read() {
        val mine = turn
        // A look that is due asks the server. The held list's age counts from when its request left, a moment after the look
        // before this one, so it could pass for current still, and the next request be another EVERY_MS off.
        val overdue = due()
        busy = true
        checked = elapsed()
        // What is so at this moment is shown before anything is asked: the clock may have moved since the last look.
        publish()
        reading =
            scope.launch {
                try {
                    refresh(overdue)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // Nothing unforeseen may leave an old list standing as current.
                    if (mine == turn) {
                        if (site == WarningsSite.OFF) stayOff() else failed = true
                    }
                } finally {
                    if (mine == turn) {
                        busy = false
                        pending.clear()
                    }
                }
                publish()
                if (again) {
                    again = false
                    if (running) catchUp(failed || Source.entries.any { missing(it) != null })
                }
            }
    }

    /** Reads the list and, with it, the shapes that are not here. */
    private suspend fun refresh(overdue: Boolean) {
        val before = listed
        val answer = readList(fresh = overdue)
        when (answer) {
            is Answer.Got -> take(answer.listed)
            Answer.Off -> return off()
            Answer.Failed -> {
                if (site == WarningsSite.OFF) return stayOff()
                failed = true
                if (listed == null) restore()
            }
        }
        readAreas()
        // Also where a newer list was taken on the way to the shapes, after a first answer that failed.
        if (answer is Answer.Got || listed !== before) {
            save()
            readTexts()
        }
    }

    /** The shapes the list names and that are not here. */
    private suspend fun readAreas() {
        val wanting = Source.entries.filter { missing(it) != null }
        if (wanting.isEmpty()) return
        pending += wanting
        // The levels and the warnings are not kept waiting for the outlines.
        publish()
        // Read once more past the cache, once for all sources.
        val once = Mutex()
        var second: Answer? = null
        val reread: suspend () -> Answer = { once.withLock { second ?: readList(fresh = true).also { second = it } } }
        coroutineScope {
            for (source in wanting) {
                launch {
                    readShapes(source, reread)
                    pending -= source
                    if (pending.isNotEmpty()) publish()
                }
            }
        }
    }

    /** A newer list is here. */
    private fun take(next: Listed) {
        listed = next
        site = WarningsSite.ON
        retrying = false
        failed = false
        // A newer answer with no walk on takes the kept copy away.
        if (!walking) drop()
    }

    /** The site has the warnings off: nothing of them is held or asked for. */
    private fun off() {
        site = WarningsSite.OFF
        listed = null
        held.clear()
        dead.clear()
        wholes.clear()
        failed = false
        stopAsking()
        drop()
        stayOff()
    }

    private fun drop() = keeping { store.forget() }

    private fun keeping(work: suspend () -> Unit) {
        scope.launch { storing.withLock { work() } }
    }

    /** While a walk is on, what is here is kept on the phone, as far as anything of it still holds. */
    private fun save() {
        if (!walking) return
        val current = listed ?: return
        // A copy that was taken is not written back: it is as it was, or gone.
        val raw = current.raw ?: return
        val at = now()
        val holding = Source.entries.filter { holds(current.list, it, at, failed) }
        // Nothing left: an older copy, with a warning since called off, must not stand in for this.
        if (holding.isEmpty()) return drop()
        val shapes =
            holding
                .mapNotNull { source ->
                    held[source]?.takeIf { it.hash == current.list[source]?.shapes }?.let { source to KeptShapes(it.hash, it.json) }
                }.toMap()
        // The app's language, or until that has come the one there is: a change of language loses no warning's words.
        val languages = listOf(language()) + WarningLanguage.entries
        val texts =
            holding
                .mapNotNull { source ->
                    languages.firstNotNullOfOrNull { of ->
                        wholes[source to of]?.let { source to KeptTexts(of, it.listed, it.body) }
                    }
                }.toMap()
        val kept = KeptWarnings(raw, shapes, texts, Source.entries.mapNotNull { current.list[it]?.fetched }.maxOrNull())
        keeping { store.write(kept) }
    }

    /** What of the copy could be read: each part by itself, as the answers are. */
    private class Restored(
        val list: WarningList?,
        val shapes: Map<Source, Held>,
    )

    /** The kept copy, where there is no list and none can be had. One in which nothing holds any more is removed. */
    private suspend fun restore() {
        // Behind any write on its way.
        val copy = storing.withLock { store.read() } ?: return
        val read =
            withContext(parsing) {
                Restored(
                    WarningRead.list(copy.list),
                    copy.shapes
                        .mapNotNull { (source, one) ->
                            val json =
                                try {
                                    JSONObject(one.json)
                                } catch (_: JSONException) {
                                    null
                                }
                            readShapes(source, one.hash, one.json, json)?.let { source to it }
                        }.toMap(),
                )
            }
        if (listed != null || site == WarningsSite.OFF) return
        val list = read.list
        // A kept list is one that could not be had again.
        if (list == null || Source.entries.none { holds(list, it, now(), true) }) return drop()
        site = WarningsSite.ON
        listed = Listed(list, etag = null, maxAgeMs = 0, received = elapsed(), raw = null)
        held.putAll(read.shapes)
        for ((source, one) in copy.texts) {
            wholes[source to one.language] = Whole(one.body, etag = null, listed = one.listed, expires = 0)
        }
    }

    private fun readShapes(
        source: Source,
        hash: String,
        json: String,
        body: JSONObject?,
    ): Held? =
        if (source == Source.AVALANCHE) {
            WarningRead.regions(body)?.let { Held(hash, json, regions = it) }
        } else {
            WarningRead.outlines(body)?.let { Held(hash, json, outlines = it) }
        }

    /** The whole warnings that the list has and are not here, asked for while a walk is on. */
    private fun readTexts() {
        if (!walking || failed || site == WarningsSite.OFF || elapsed() < holdUntil) return
        val current = listed?.takeIf { it.raw != null }?.list ?: return
        val of = language()
        for (source in Source.entries) {
            if (asking[source]?.job?.isActive == true || !holds(current, source, now())) continue
            val here = wholes[source to of]
            if (here != null && here.listed == current[source]?.fetched) continue
            asking[source] = Ask(scope.launch { fetch(source, of) }, elapsed())
        }
    }

    /** [fresh]: past the cache, so that the server is asked whatever the age of the list held. */
    private suspend fun readList(fresh: Boolean): Answer {
        val have = listed
        val sent = elapsed()
        if (!fresh && have != null && sent - have.received < have.maxAgeMs) return Answer.Got(have)
        val reply = api.list(have?.etag)
        holdIfTold(reply)
        val maxAge = reply.maxAgeS?.times(1000)
        return when {
            reply.status == NOT_FOUND -> Answer.Off
            reply.status == NOT_MODIFIED && have != null ->
                Answer.Got(Listed(have.list, have.etag, maxAge ?: have.maxAgeMs, sent, have.raw))
            reply.ok() ->
                withContext(parsing) { WarningRead.list(reply.body) }
                    ?.let { Answer.Got(Listed(it, reply.etag, maxAge ?: 0, sent, reply.body)) }
                    ?: Answer.Failed
            else -> Answer.Failed
        }
    }

    private fun holdIfTold(reply: Reply) {
        if (reply.status == TOO_MANY) holdUntil = elapsed() + max(HELD_MS, (reply.retryAfterS ?: 0) * 1000)
    }

    private fun Reply.ok() = status in 200..299 && body != null

    /** The hash of the shapes the list names for [source], when they are not here and may still be had. */
    private fun missing(source: Source): String? {
        val hash = listed?.list?.get(source)?.shapes ?: return null
        return hash.takeIf { held[source]?.hash != it && it !in dead }
    }

    /** The shapes the list names, asked for once. */
    private suspend fun readShapes(
        source: Source,
        reread: suspend () -> Answer,
    ) {
        val hash = missing(source) ?: return
        var asked = hash
        var reply = api.shapes(hash)
        holdIfTold(reply)
        if (reply.status == NOT_FOUND) {
            when (val next = reread()) {
                is Answer.Got -> take(next.listed)
                Answer.Off -> return off()
                Answer.Failed -> return
            }
            val newer = listed?.list?.get(source)?.shapes
            if (newer == null || newer == hash || newer in dead) {
                dead += hash
                return
            }
            asked = newer
            reply = api.shapes(asked)
            holdIfTold(reply)
            if (reply.status != HttpURLConnection.HTTP_OK) {
                // The first hash is gone for good; the second is only if it too is said to be.
                dead += hash
                if (reply.status == NOT_FOUND) dead += asked
                return
            }
        }
        if (!reply.ok()) return
        val read = withContext(parsing) { readShapes(source, asked, reply.body.toString(), reply.body) }
        // Another source's answer may have said that the warnings are off.
        if (read != null && site != WarningsSite.OFF) held[source] = read
    }

    /**
     * The whole warnings of [source], asked at each opening, past what is held only when that is too old or from before the
     * list. Where the network gives none, the ones held serve, said to be old, unless they are from before the list shown.
     */
    private suspend fun <W : WholeWarning> texts(
        source: Source,
        language: WarningLanguage,
        parse: (JSONObject?, Long) -> Texts<W>,
    ): Texts<W> {
        if (site == WarningsSite.OFF) return Texts.unavailable()
        val key = source to language
        val under = listed?.list?.get(source)?.fetched
        val kept = wholes[key]

        suspend fun read(body: JSONObject) = withContext(parsing) { parse(body, now()) }

        if (kept != null && kept.listed == under && elapsed() < kept.expires) return read(kept.body)
        val body = fetch(source, language)
        if (body != null) return read(body)
        val here = wholes[key] ?: return Texts.unavailable()
        val old = read(here.body)
        val shownNow = listed?.list?.get(source)?.fetched
        val fetched = old.fetched
        val current = here.listed == shownNow || (fetched != null && shownNow != null && fetched >= shownNow)
        return if (old.state == SourceState.UNAVAILABLE || !current) Texts.unavailable() else old.copy(state = SourceState.OLD)
    }

    /**
     * Asks for the whole warnings of [source]; what comes is held, and kept while a walk is on. Null where none came. **The
     * newest question wins**: an answer that comes after a later question's changes nothing, and that one's is given instead.
     */
    private suspend fun fetch(
        source: Source,
        language: WarningLanguage,
    ): JSONObject? {
        val key = source to language
        val question = ++questions
        val under = listed?.list?.get(source)?.fetched
        val kept = wholes[key]
        val sent = elapsed()
        val reply = api.texts(source, language, kept?.etag)
        holdIfTold(reply)
        val body = (if (reply.status == NOT_MODIFIED) kept?.body else reply.body?.takeIf { reply.ok() }) ?: return null
        val gone =
            withContext(parsing) {
                when (source) {
                    Source.AVALANCHE -> WarningRead.avalancheTexts(body, now())
                    Source.FLOOD, Source.LANDSLIDE -> WarningRead.hazardTexts(body, now())
                    Source.WEATHER -> WarningRead.metTexts(body, now())
                }.state == SourceState.UNAVAILABLE
            }
        // Another answer may have said meanwhile that the warnings are off.
        if (site == WarningsSite.OFF) return null
        if (question < (answered[key] ?: 0)) return wholes[key]?.body
        answered[key] = question
        if (gone) {
            wholes.remove(key)
        } else {
            wholes[key] = Whole(body, reply.etag ?: kept?.etag, under, sent + (reply.maxAgeS ?: 0) * 1000)
        }
        save()
        return body
    }

    private fun publish() {
        // A copy in which nothing holds any more goes as soon as that is seen.
        val current = listed
        if (current != null && failed && Source.entries.none { holds(current.list, it, now(), true) }) drop()
        mutableShown.value = make()
    }

    /** The list was asked for so long ago that nothing in it is current. */
    private fun stale(of: Listed) = elapsed() - of.received > STALE_MS

    /** What there is to show at this moment. */
    private fun make(): ShownWarnings {
        val at = now()
        val current = listed
        if (current == null) {
            // On its way, unless it is already known to fail or to be off: that goes on being said while it is asked again.
            val coming = busy && !failed && site != WarningsSite.OFF
            return ShownWarnings(
                site,
                ShownAvalanche(SourceState.UNAVAILABLE, pending = coming),
                ShownAreas(SourceState.UNAVAILABLE, pending = coming),
                ShownAreas(SourceState.UNAVAILABLE, pending = coming),
                // The list is what says that MET's are part of the site.
                weather = null,
                at = at,
            )
        }
        val doubtful = failed || stale(current)
        val list = current.list
        return ShownWarnings(
            site,
            avalanche(list.avalanche, doubtful, at),
            areas(Source.FLOOD, list.flood, doubtful, at),
            areas(Source.LANDSLIDE, list.landslide, doubtful, at),
            list.weather?.let { areas(Source.WEATHER, it, doubtful, at) },
            at,
        )
    }

    private fun avalanche(
        source: AvalancheList,
        doubtful: Boolean,
        at: Long,
    ): ShownAvalanche {
        val days = holding(source.days, at)
        if (days.isEmpty()) return ShownAvalanche(SourceState.UNAVAILABLE)
        // Regions of another hash are not drawn: the numbers may have moved.
        val regions = held[Source.AVALANCHE]?.takeIf { it.hash == source.shapes }?.regions
        return ShownAvalanche(
            state = if (doubtful || source.state == SourceState.OLD) SourceState.OLD else SourceState.OK,
            fetched = source.fetched,
            days = days,
            regions = regions,
            areas = regions != null,
            pending = regions == null && Source.AVALANCHE in pending,
        )
    }

    private fun <W : BriefWarning> areas(
        name: Source,
        source: AreaList<W>,
        listDoubtful: Boolean,
        at: Long,
    ): ShownAreas<W> {
        // As `failing` but for age: an old list that nothing has failed for is being read again.
        val failing = failed || source.state != SourceState.OK
        val doubtful = listDoubtful || failing
        val warnings = running(source.warnings, source.fetched, doubtful, at)
        // An empty list speaks only of now: an old one is asked about again before anything is said.
        if (source.state == SourceState.UNAVAILABLE || (warnings.isEmpty() && doubtful)) {
            return ShownAreas(SourceState.UNAVAILABLE, pending = busy && !failing)
        }
        val counted = warnings.mapTo(HashSet()) { it.id }
        val here = held[name]
        val same = here != null && here.hash == source.shapes
        // An outline goes by its warning's id, so what is here serves a new set while that is fetched.
        val outlines = here?.outlines?.takeIf { source.shapes != null && (same || name in pending) }
        val all = warnings.all { outlines?.containsKey(it.id) == true }
        return ShownAreas(
            state = if (doubtful) SourceState.OLD else SourceState.OK,
            fetched = source.fetched,
            warnings = warnings,
            lapsed =
                if (doubtful) {
                    source.warnings
                        .filter { it.to == null && it.id !in counted }
                        .mapTo(HashSet()) { it.id }
                } else {
                    emptySet()
                },
            outlines = outlines,
            areas = all,
            // Outlines of another set under the same numbers may be smaller than the areas are now.
            pending = name in pending && (!all || !same),
        )
    }
}
