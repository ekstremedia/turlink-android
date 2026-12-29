package no.turlink.app.weather

import android.content.Context
import android.content.SharedPreferences
import no.turlink.app.recording.Zone
import no.turlink.app.recording.Zones

/**
 * What the phone keeps of the weather it has asked for, so that a change of the hidden zones tells nothing by itself (R46): a
 * mark that changes when the zones' cuts do, the cell last asked about, the start of the last previewed outing and the cells
 * held. The zones themselves are never copied here.
 */
data class Remembered(
    /** The mark of the zones as last read. */
    val zones: String? = null,
    /** The cell looked at when the last request left. */
    val told: String? = null,
    /** The cells nothing is asked for. */
    val held: List<String> = emptyList(),
    /** Everything was removed after something had been asked: nothing is asked until the map has moved. */
    val wiped: Boolean = false,
    /** The cell of the start of the last previewed outing, as judged while the zones were as the map last saw them. */
    val outing: String? = null,
    /** Starts of previewed outings that were shown while the zones differed from that: held as [held] is. */
    val starts: List<String> = emptyList(),
)

/** Where [Remembered] is kept. */
interface WeatherStore {
    fun read(): Remembered

    fun write(state: Remembered)
}

/** A [WeatherStore] that lives as long as the process: a test's, and a graph's before a real one is given. */
class MemoryWeatherStore(
    private var state: Remembered = Remembered(),
) : WeatherStore {
    override fun read() = state

    override fun write(state: Remembered) {
        this.state = state
    }
}

/**
 * [Remembered] in the preferences file [PREFS_NAME], which is not backed up and which "Remove everything" deletes with the
 * rest. The file is asked for at each use, so that nothing holds on to a deleted one.
 */
class PreferencesWeatherStore(
    private val preferences: () -> SharedPreferences,
) : WeatherStore {
    override fun read(): Remembered =
        preferences().run {
            Remembered(
                zones = getString(ZONES, null),
                told = getString(TOLD, null),
                // A cell is "hundredths,hundredths": the list is joined with what no cell holds.
                held = getString(HELD, null)?.split(SEPARATOR).orEmpty(),
                wiped = getBoolean(WIPED, false),
                outing = getString(OUTING, null),
                starts = getString(STARTS, null)?.split(SEPARATOR).orEmpty(),
            )
        }

    /** Handed to the system, which writes it in the background: it is written from the main thread too. */
    override fun write(state: Remembered) {
        preferences()
            .edit()
            .clear()
            .putString(ZONES, state.zones)
            .putString(TOLD, state.told)
            .putString(HELD, state.held.takeIf { it.isNotEmpty() }?.joinToString(SEPARATOR))
            .putBoolean(WIPED, state.wiped)
            .putString(OUTING, state.outing)
            .putString(STARTS, state.starts.takeIf { it.isNotEmpty() }?.joinToString(SEPARATOR))
            .apply()
    }

    companion object {
        const val PREFS_NAME = "turlink_weather"
        private const val ZONES = "zones"
        private const val TOLD = "told"
        private const val HELD = "held"
        private const val WIPED = "wiped"
        private const val OUTING = "outing"
        private const val STARTS = "starts"
        private const val SEPARATOR = ";"
    }
}

/**
 * A port of `resources/js/weather/memory.ts`. What is sent is to follow from where the map is moved, never from a change of
 * the zones: a request that comes as a zone is removed or resized, under a map that stands still, would say that there was one.
 * So from the change on, the cell looked at then, and the one last asked about, are left alone until the map has moved from one
 * of them to another cell or the app starts afresh. The held cells stay on disk for route starts even after a restart.
 *
 * A route preview asks about one place the map need not look at, the start of its outing. That is never taken for a look
 * ([holdsStart]), but a change of the zones holds the start as it holds the cell on screen, also a change that the map never
 * looks under because it is taken back first.
 *
 * "Remove everything from this device" takes the zones, the cells and the mark ([erasing], [erased]). Once anything has been
 * asked, all that stays is that something was, and nothing is asked until the map has moved.
 *
 * One object for the process ([of]), since the erase runs off the main thread while the map's client may be at work.
 */
class WeatherMemory(
    private val store: WeatherStore,
) {
    private var state: Remembered? = null

    /** A fresh process may ask about its map again. Recreating a screen or changing accounts is not a restart. */
    private var editedHere = false

    /** The cell looked at the time before, since the map's load ([newLoad]). */
    private var last: String? = null

    /**
     * While wiped: the cells left alone, and how many there may be. The cell on screen at the wipe is one. A map starts on a
     * view of its own and then jumps to where the person is, so until it has been seen to move since its load there are two.
     * Never stored.
     */
    private var quiet = emptyList<String>()
    private var room = 2
    private var moved = false

    /** The cells that are the app's and not the person's since the map's load ([appWent]). Never stored. */
    private var appCells = emptySet<String>()

    /**
     * A start was held since the map's last look. The map's next move may be one made before the change that held it, so it
     * releases no start. Never stored.
     */
    private var unlooked = false

    /** "Remove everything" is under way: nothing is asked and nothing is written. */
    private var closed = false

    private fun state(): Remembered = state ?: store.read().also { state = it }

    private fun save(next: Remembered) {
        state = next
        store.write(next)
    }

    /** Whether an erase is under way, so that nothing of the device is to be read for the weather. */
    @get:Synchronized
    val erasingNow: Boolean get() = closed

    /** Remember a save even if the map has not read the previous zones yet. */
    @Synchronized
    internal fun zoneEdited() {
        if (!closed) editedHere = true
    }

    /** A tap on a Yr link must not release a hold or count as a move, even if it discovers a zone edit. */
    @Synchronized
    internal fun sameZones(zones: List<Zone>): Boolean = !closed && state().zones == mark(zones)

    /** Whether the map has been seen to move since its load. */
    @get:Synchronized
    val hasMoved: Boolean get() = moved

    /**
     * R46's page load: a map made anew, or one whose camera was thrown away (another owner, "Remove everything", a new model
     * in a process that lived on). What the load had seen goes, what is stored stays.
     */
    @Synchronized
    fun newLoad() {
        last = null
        quiet = emptyList()
        room = 2
        moved = false
        appCells = emptySet()
        unlooked = false
    }

    /**
     * The map has been in [cells] by no doing of the person's: where it rested after a move of the app's own, or without
     * having moved, or where a move was broken off. They are the app's from here on, but for those [stoodOn] already.
     */
    @Synchronized
    fun appWent(
        cells: Set<String>,
        stoodOn: Set<String>,
    ) {
        appCells = appCells + (cells - stoodOn)
    }

    /**
     * Takes note of the zones as just read while the map looks at [cell], and says whether nothing may be asked for it. The
     * first read has nothing to compare with. [camera] is the cell of the camera's own target, another one than [cell] where
     * a pane moves the middle that is looked at.
     *
     * While cells are held, or a removal's quiet stands, a cell of the app's ([appWent]) releases nothing, is no move, and
     * nothing is asked for it, however many cells went before it. Once the person's own moves have ended either, it is a cell
     * like any other.
     */
    @Synchronized
    fun holds(
        zones: List<Zone>,
        cell: String,
        camera: String = cell,
    ): Boolean {
        if (closed) return true
        val alreadyRead = state != null
        var next = state()
        val now = mark(zones)
        val before = last
        val ofApp = cell in appCells || camera in appCells
        if ((next.zones != null || editedHere) && next.zones != now) {
            // A change first noticed on cold start may predate the process. Keep its hold for previews alone.
            editedHere = editedHere || alreadyRead
            next = next.copy(held = listOfNotNull(next.told, cell, next.outing))
        } else if (!ofApp && before != null && next.isHeld(before) && !next.isHeld(cell)) {
            // Only the person's move away from a held cell releases.
            editedHere = false
            next = next.copy(held = emptyList(), starts = if (unlooked) next.starts else emptyList())
        }
        unlooked = false
        next = next.copy(zones = now)
        if (!ofApp && before != null && before != cell) moved = true
        last = cell
        val still = next.wiped && stillSinceWipe(cell, ofApp)
        // A move of the person's to one cell more than there is room for ends it.
        if (next.wiped && !still) next = next.copy(wiped = false)
        save(next)
        val appHeld = ofApp && (next.held.isNotEmpty() || next.starts.isNotEmpty())
        return still || (editedHere && (cell in next.held || appHeld)) || cell in next.starts
    }

    /**
     * Whether nothing may be asked about [cell], the start of an outing in a route preview. It notes that a preview is about
     * it and nothing of where the map is: no look, no move and no release of what is held. A start seen while the zones are
     * other than the map last saw them is held from then on; the mark stays the map's, so that its next look still finds the
     * change.
     */
    @Synchronized
    fun holdsStart(
        zones: List<Zone>,
        cell: String,
    ): Boolean {
        if (closed) return true
        var next = state()
        val now = mark(zones)
        if (next.zones == null) next = next.copy(zones = now)
        if (next.zones == now) {
            // Not after a change: the map's look is still to hold the start that was on show when it came.
            next = next.copy(outing = cell)
        } else {
            unlooked = true
            if (cell !in next.starts) next = next.copy(starts = next.starts + cell)
        }
        save(next)
        return next.wiped || next.isHeld(cell)
    }

    /** A request about the start of an outing is about to leave: what "Remove everything" goes by, should the map never ask. */
    @Synchronized
    fun toldStart(cell: String): Boolean {
        if (closed) return false
        val before = state()
        if (before.told == null) save(before.copy(told = cell))
        return true
    }

    /** Whether a change of the zones holds [cell]: on screen then, last asked about, or the start of a preview. */
    private fun Remembered.isHeld(cell: String) = cell in held || cell in starts

    private fun stillSinceWipe(
        cell: String,
        ofApp: Boolean,
    ): Boolean =
        when {
            cell in quiet -> true
            ofApp || quiet.size < room -> {
                quiet = quiet + cell
                true
            }
            else -> false
        }

    /** A request for what is looked at in [cell] is about to leave; false while an erase is under way, and then it must not. */
    @Synchronized
    fun told(cell: String): Boolean {
        if (closed) return false
        save(state().copy(told = cell))
        return true
    }

    /** "Remove everything" begins: nothing more is asked or written until [erased]. */
    @Synchronized
    fun erasing() {
        // Read now: the file is about to go, and what it said decides what stays.
        state()
        closed = true
    }

    /**
     * The erase is over. Where it [swept] the device, the zones, the cells and the mark are gone; where any request had left,
     * a bare "wiped" stays. Where it did not, everything is as it was.
     */
    @Synchronized
    fun erased(swept: Boolean) {
        closed = false
        if (swept) forget()
    }

    private fun forget() {
        val before = state()
        val asked = before.told != null || before.wiped
        editedHere = false
        quiet = listOfNotNull(last)
        room = if (moved) 1 else 2
        // Nothing is written where nothing was asked: the file stays away.
        if (asked) save(Remembered(wiped = true)) else state = Remembered()
    }

    companion object {
        @Volatile
        private var instance: Pair<Context, WeatherMemory>? = null

        /** The process's memory on the device's own preferences. */
        fun of(context: Context): WeatherMemory {
            val app = context.applicationContext
            return instance?.takeIf { it.first === app }?.second
                ?: synchronized(this) {
                    instance?.takeIf { it.first === app }?.second
                        ?: WeatherMemory(
                            PreferencesWeatherStore {
                                app.getSharedPreferences(PreferencesWeatherStore.PREFS_NAME, Context.MODE_PRIVATE)
                            },
                        ).also { instance = app to it }
                }
        }

        /** FNV-1a over what the zones cut: equal for equal cuts, and not readable back. */
        internal fun mark(zones: List<Zone>): String {
            val cuts =
                zones.map {
                    val cut = Zones.cutCircle(it)
                    "${cut.centre.lat},${cut.centre.lon},${cut.radius}"
                }
            var hash = 0x811c9dc5.toInt()
            for (char in cuts.sorted().joinToString(";")) hash = (hash xor char.code) * 0x01000193
            return hash.toUInt().toString(36)
        }
    }
}
