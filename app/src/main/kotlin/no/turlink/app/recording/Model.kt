package no.turlink.app.recording

/*
 * What a walk leaves on this device, as plain data: the recorder writes it, the store keeps it, the
 * uploader reads the queue and the screens read the rest. Nothing here has behaviour of its own and
 * nothing here knows Room.
 *
 * Everything is a port of `resources/js/record/types.ts` in the server repository (`docs/map-screen.md`,
 * R11 to R24), so a rule that the web's tests pin is the same rule here.
 */

/** Whose a walk is: [GUEST] (nobody was signed in) or `a<id>` (an account's number). Map-screen R23's lock. */
typealias Owner = String

/** The owners a device knows. */
object Owners {
    const val GUEST: Owner = "guest"

    /** The owner of the account whose server-side id is [id] (`AccountUser.id`). */
    fun account(id: Long): Owner = "a$id"
}

/** A place on the earth in degrees (WGS 84). */
data class LatLon(
    val lat: Double,
    val lon: Double,
)

/** Metres between two places: the core's ruler (`Geodesy`), or a stand-in in a test. */
fun interface Metres {
    fun between(
        from: LatLon,
        to: LatLon,
    ): Double
}

/** A clock in UTC milliseconds, injected so that every timing rule (30 minutes, 15 seconds, the backoff) is tested without waiting. */
fun interface Clock {
    fun now(): Long
}

/**
 * One fix as the contract's point (`docs/app-api.md`, "One point"): the position the phone gave and, merged on by
 * [SensorMerge], what its other sensors said. Every key but the first three is optional: a sensor the phone has not,
 * that is switched off or that did not answer is `null`, and a key that is `null` is not sent.
 *
 * Units are the contract's: metres, metres per second, degrees, hectopascals, degrees Celsius. [ele] is metres above
 * **mean** sea level, always; whoever fills it (the location service) converts an ellipsoid height first or leaves it out.
 */
data class Fix(
    /** When the fix was taken, UTC milliseconds. */
    val t: Long,
    val lat: Double,
    val lon: Double,
    val ele: Double? = null,
    val hAcc: Double? = null,
    val vAcc: Double? = null,
    val speed: Double? = null,
    /** Direction of travel in degrees from north, 0 up to but not 360. */
    val bearing: Double? = null,
    /** The direction the phone points, from the compass. Not the direction of travel. */
    val compass: Double? = null,
    val pressure: Double? = null,
    /** Steps since the recording began, not counting steps inside a hidden zone (on the queue's copy; the original keeps them all). */
    val steps: Int? = null,
    val battery: Int? = null,
    val charging: Boolean? = null,
    val batteryTemp: Double? = null,
    val netTransport: String? = null,
    val netMetered: Boolean? = null,
    val netRoaming: Boolean? = null,
    val netValidated: Boolean? = null,
    val netType: String? = null,
    val netSignalDbm: Int? = null,
    val detectedActivity: String? = null,
    val satellites: Int? = null,
) {
    val place: LatLon get() = LatLon(lat, lon)
}

/**
 * An original: a fix and where it stands in its walk. [n] counts from 0 over every fix of the walk, hidden ones included.
 * The originals are the person's own record and export; **the upload never reads them** (R19).
 */
data class Original(
    val n: Int,
    val fix: Fix,
    /** Inside a hidden zone (R19): kept, never queued. */
    val hidden: Boolean,
    /** The first fix after a break (a restart or a pause): a break in the original and in the upload. */
    val gap: Boolean = false,
)

/**
 * A fix after the hidden zones cut it, waiting for the server. The position of an entry in its walk's queue **is** its `seq`
 * (0, 1, 2 … without a hole), so dropping an entry renumbers the rest by itself. [n] is the original it came from, kept so that
 * "Still recording?" can take back the stretch after the movement ended; it is a number, not a reference: the queue has no way
 * to read an original.
 */
data class QueueEntry(
    val n: Int,
    val fix: Fix,
    /** This point starts a new segment: the line is not joined to the point before it. */
    val newSegment: Boolean = false,
)

/**
 * Why the upload leaves a walk alone: [REJECTED] (the server will not take the trip: the screen says so), [GONE] (the
 * server deleted it: the list of trips takes it away from this device once nothing of it is unsent, R24) or [DISCARDED] (the
 * person deleted it, and it goes as soon as the round that may be sending it is over, [Library.discard]).
 */
enum class UploadFailure { REJECTED, GONE, DISCARDED }

/** A stretch of `seq` to delete on the server, both ends included (`DELETE trips/{uuid}/points?ranges=`). */
data class SeqRange(
    val from: Int,
    val to: Int,
)

/** A walk on this device (the web's `TripRecord`). */
data class Walk(
    val uuid: String,
    val owner: Owner,
    val startedAtMs: Long,
    /** Set when the walk has ended (Save, or where the movement ended). */
    val endedAtMs: Long? = null,
    val running: Boolean = true,
    val utcOffsetS: Int = 0,
    /** The language the end request names, so the server names the trip in it. */
    val lang: String = "nb",
    /** The server's name once it has one; a guest's trip is named by the date alone, made on the device. */
    val name: String? = null,
    /** The number the next fix will have ([Original.n]). */
    val nextN: Int = 0,
    /** The time of the latest fix, for the gap after a restart (R15). */
    val lastFixMs: Long = startedAtMs,
    /** The whole walk's distance in metres, hidden stretches included (the walk bar's number). */
    val distanceM: Double = 0.0,
    /** The running time in milliseconds up to [clockFromMs], or all of it while the clock is stopped. */
    val runMs: Long = 0,
    /** When the clock last started (the first kept fix, a Continue); null while it is stopped. */
    val clockFromMs: Long? = null,
    /** While the walk is paused, the moment of the press on the wall clock. Its presence is what "paused" means on the device. */
    val pausedAtMs: Long? = null,
    /** The 30-minute reminder of this pause was shown (once for each pause, also across a kill). */
    val pauseReminded: Boolean = false,
    /** The name the person typed in the finish dialog (R37): theirs, sent with the end, never replaced by the server's. */
    val typedName: String? = null,
    /** The sensor's step counter at the previous kept fix, for the next fix's difference. Null at the start and after a gap. */
    val lastStepCounter: Long? = null,
    /** Steps since the recording began, all of them (the original's number). */
    val stepsTotal: Int = 0,
    /** Steps since the recording began outside the hidden zones: what the queue's points carry. */
    val stepsOutside: Int = 0,
    /** What the upload has done with it begins here: the `PUT` was sent, answered or not, so the server may hold the trip and a discard must delete it there too. */
    val putSent: Boolean = false,
    /** The server has this trip (a `PUT` was answered). */
    val created: Boolean = false,
    /** The number the server wants next; the queue's entries before it are sent. */
    val nextSeq: Int = 0,
    /** The end of the batch that was sent and not answered: the server may hold those points, so [nextSeq] may be behind. */
    val maybeSentTo: Int? = null,
    /** The server has the end or the walk was kept entirely on this device. */
    val endSent: Boolean = false,
    /** Stretches of `seq` to delete on the server before anything else (R14, R21). */
    val pendingDeletes: List<SeqRange> = emptyList(),
    val failed: UploadFailure? = null,
    /** What was cut off it since it was sent (R44). */
    val cut: Cut? = null,
    /** What live sharing knows of the walk (D72); null for a walk that never had a secret made for it. */
    val live: LiveState? = null,
    /**
     * The hidden zones changed after this walk started, so it is **never shared live again** (`docs/app-api.md`, "Hidden
     * zones"). Set in the same step as the zone change ([WalkStore.putZone], [WalkStore.deleteZone]) and never taken back.
     */
    val zonesChanged: Boolean = false,
    /** After a cut, delayed batches bearing an older epoch must not reuse the new numbering. */
    val uploadEpoch: Long = 0,
    /** Removed positions keep their numbers. Still-stop can move the end back into any earlier gap. */
    val hiddenRanges: List<SeqRange> = emptyList(),
) {
    /** How many of the currently confirmed positions at the end were removed by a hidden zone. */
    val deletedTail: Int
        get() {
            var visible = nextSeq
            for (range in hiddenRanges.asReversed()) {
                if (range.to < visible - 1) break
                visible = minOf(visible, range.from)
            }
            return nextSeq - visible
        }

    /** The walk is paused (R13): the one fact that says so. */
    val paused: Boolean get() = pausedAtMs != null

    /** The running time at [now] (R13, R36): what was counted before the clock last started, and the time since. */
    fun runningMs(now: Long): Long = runMs + (clockFromMs?.let { maxOf(0, now - it) } ?: 0)

    /** The walk ended at [at]: the running time is counted up to there, and no clock goes on after it. */
    fun over(at: Long): Walk =
        copy(
            running = false,
            endedAtMs = at,
            runMs = runningMs(at),
            clockFromMs = null,
            pausedAtMs = null,
            pauseReminded = false,
            // The secret goes with the walk's end, and a sharing that stands is to be stopped (D72), in this very write.
            live = live?.walkOver(),
        )
}

/**
 * A walk's live sharing as the device keeps it (D72; `docs/app-api.md`, "Sharing my own walk"). It is in the app's database,
 * which is never backed up, and the secret goes when the walk ends.
 */
data class LiveState(
    /** The walk's own secret, made before its first `PUT`. A bearer secret: never logged ([toString] leaves it out). */
    val secret: String? = null,
    /** The server's name for this stored trip, from the `PUT`. */
    val generation: String? = null,
    /** The last upload revision the server answered. Null when it has to be read again before anything else is sent. */
    val revision: String? = null,
    /** The sharing that stands on the server, or that was asked for and has no answer yet. */
    val share: LiveShare? = null,
    /** The sharing is being stopped: no renewal and no `live_epoch`, and `DELETE` until it has its `204`. */
    val stop: Boolean = false,
    /** Why the sharing stopped without the person asking for it, until the person has seen it. */
    val ended: LiveEnd? = null,
    /**
     * A rename went past a batch without its answer and was not answered itself: if it was taken, the server will refuse every
     * choice for this walk. Cleared by a choice the server takes.
     */
    val renameUnsure: Boolean = false,
) {
    /** What the walk's end leaves: no secret and no revision, and a sharing that stands is to be stopped. */
    fun walkOver(): LiveState = copy(secret = null, revision = null, stop = share != null, ended = null)

    override fun toString(): String =
        "LiveState(share=$share, stop=$stop, ended=$ended, secret=${if (secret == null) "none" else "<redacted>"})"
}

/** How a live link can be opened. Only this choice is stored, never its code or password. */
enum class LiveLinkAccess { ANYONE, PASSWORD }

/** What the person chose to share a walk with. */
data class LiveShare(
    /** The `consent_epoch` of the choice: what a batch carries as `live_epoch`. */
    val epoch: Long,
    /** The friendships the person confirmed. The server's audience may only ever be among these. */
    val friends: List<Int>,
    /** When the eight hours of the choice are over, on the device's clock. */
    val untilMs: Long,
    /** Sent and not answered: what the server holds is unknown, so it is stopped. */
    val pending: Boolean = false,
    /** Non-null for a link instead of friends. */
    val link: LiveLinkAccess? = null,
    /** What the link shows, as `LiveLinkParts`. The app's first links, stored without it, showed the trail and the position. */
    val mask: Int = if (link == null) 0 else 3,
    /** The link shows a planned route. Its line is never stored here. */
    val route: Boolean = false,
    /** The server keeps the link for a while when the phone loses contact, and tells who follows. */
    val waits: Boolean = false,
    /** What stood before a change of a link that is not answered yet ([pending]): one of the two is what the server holds. */
    val replaces: LiveShare? = null,
) {
    /** The server may keep this for a while without contact. A link that is not answered yet counts: its answer would have said. */
    val mayWait: Boolean get() = link != null && (waits || pending)
}

/** Why a live sharing stopped without the person asking for it (D72). */
enum class LiveEnd {
    /** The hidden zones changed, or cannot be read. */
    ZONES,

    /** The lease ran out: no network, or the app or the phone did not run. */
    LAPSED,

    /** The eight hours are over. */
    EXPIRED,

    /** None of the chosen friends has access any longer. */
    NOBODY,

    /** The upload is no longer "While I record", or the network is one the person does not allow. */
    UPLOAD,

    /** The choice was sent and no answer came. */
    UNCONFIRMED,

    /** The server refused it, or its sign-in ended. */
    FAILED,
}

/** A hidden zone (R19, R20). Never sent anywhere. */
data class Zone(
    val id: Long,
    val lat: Double,
    val lon: Double,
    /** The circle the person drew, 100 to 1000 m. */
    val radius: Double,
    val name: String? = null,
    /**
     * The random shift fixed when the zone was made: a direction (degrees from north) and a length as a **fraction** of the
     * radius, 0.3 to 0.6 (R20). A fraction and not metres, so a zone resized from 100 m to 1 km keeps its bearing and its place
     * in that range.
     */
    val shiftBearing: Double,
    val shiftFraction: Double,
)

/** When the device uploads (decision 25, R25). */
enum class UploadMode { LIVE, AFTER, NEVER }

/** Which networks the upload may use (decision 25: "mobile data or Wi-Fi only"). */
enum class UploadNetwork { ANY, WIFI }

/** The seconds between two kept fixes (decision 25, R18). */
enum class FixInterval(
    val seconds: Int,
) {
    TEN(10),
    FIVE(5),
    TWO(2),
}

/** The optional sensors a person can switch off (decision 25), named by the contract's point key (`map-setting-sensor-{name}`). */
enum class SensorKey(
    val pointKey: String,
) {
    PRESSURE("pressure"),
    STEPS("steps"),
    BATTERY("battery"),
    NET("net"),
    ACTIVITY("detected_activity"),
    COMPASS("compass"),
    SATELLITES("satellites"),
}

/** The map's base layer (decision 35, R35): our own outdoor style, or Esri's photographs under our own trails and labels. */
enum class MapLayer { OUTDOOR, SATELLITE }

/** Which theme the app wears (R25): the system's until the person chooses. */
enum class ThemeChoice { SYSTEM, LIGHT, DARK }

/** The radar on this device (R54). Hidden keeps only the shortcut, and off removes that too. */
enum class RadarMode { OFF, OPEN, HIDDEN }

/** The settings that stay on this device (decision 25, R25). The screens of 9b read and write them. */
data class DeviceSettings(
    val upload: UploadMode = UploadMode.LIVE,
    val network: UploadNetwork = UploadNetwork.ANY,
    val interval: FixInterval = FixInterval.FIVE,
    /** Which optional sensors are merged onto a fix. All of them, to begin with: "each is kept only where the device has it". */
    val sensors: Set<SensorKey> = SensorKey.entries.toSet(),
    /** Keep the screen on while recording. */
    val screenOn: Boolean = true,
    /** The layer the map opens on. */
    val layer: MapLayer = MapLayer.OUTDOOR,
    val theme: ThemeChoice = ThemeChoice.SYSTEM,
    /** "My tracks" (R41): the person's own trips drawn under the live line, but for those chosen one by one ([TrackVisibility]). On by default. */
    val tracks: Boolean = true,
    /** The heatmap (R30): where trips went, drawn under the lines. Off by default: it is one more request for every view. */
    val heat: Boolean = false,
    /** The heatmap also counts the trips friends shared (R30). Off by default. */
    val heatFriends: Boolean = false,
    /** Show public route tiles independently of the underlying map paths (R35). */
    val routes: Boolean = true,
    /** The paths of OpenStreetMap on the map (R35). Off until switched on: volunteers draw them. */
    val paths: Boolean = false,
    /** Contour lines on the map (R35). Off until switched on. */
    val contours: Boolean = false,
    /** Huts on the map (R35). */
    val huts: Boolean = true,
    /** Peaks on the map (R35). */
    val peaks: Boolean = true,
    /** NVE's avalanche warnings on the map (R52). Off until switched on, as the two below. */
    val avalanche: Boolean = false,
    /** NVE's flood warnings on the map (R52). */
    val flood: Boolean = false,
    /** NVE's landslide warnings on the map (R52). */
    val landslide: Boolean = false,
    /** The person has pressed OK on Satellite's credits (R42): they start as the button from then on. */
    val creditsRead: Boolean = false,
    /** The layer and controls at the next start. Pictures, times and playback are never saved. */
    val radar: RadarMode = RadarMode.OFF,
)

/**
 * Whether throwing [walk] away must also tell the server: it is an account's (never a guest's), that account is the one signed in
 * now (a delete is only sent with its own owner's token), and the server may hold the trip (its `PUT` was sent, answered or not).
 */
fun owesServer(
    walk: Walk,
    signedInAs: Owner?,
): Boolean = walk.owner != Owners.GUEST && walk.owner == signedInAs && (walk.created || walk.putSent)
