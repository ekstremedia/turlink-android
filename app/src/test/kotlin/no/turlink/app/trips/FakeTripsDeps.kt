package no.turlink.app.trips

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.MemoryOwed
import no.turlink.app.recording.MemoryStores
import no.turlink.app.recording.Owed
import no.turlink.app.recording.OwedStore
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners
import no.turlink.app.recording.TrackVisibility
import no.turlink.app.recording.Zone
import no.turlink.app.sync.Login
import no.turlink.app.sync.Reply
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

/** A [BrowseApi] that answers what a test scripts and counts what it was asked: the boxes and the zooms are the privacy tests' evidence. */
class FakeBrowseApi : BrowseApi {
    // What was asked is written by the requests' threads while a test reads it: all the lists of this class.
    val linesAsked: MutableList<Box> = CopyOnWriteArrayList()
    val heatAsked: MutableList<Pair<Box, Int>> = CopyOnWriteArrayList()
    val tripsAsked: MutableList<String> = CopyOnWriteArrayList()
    val renamed: MutableList<Pair<String, String>> = CopyOnWriteArrayList()
    val tokens: MutableList<String> = CopyOnWriteArrayList()

    var linesReply: () -> Reply = { Reply(200, JSONObject("""{"type":"FeatureCollection","features":[]}""")) }
    var heatReply: () -> Reply = { Reply(200, JSONObject("""{"cell_m":100,"cells":{"lon":[10.0],"lat":[60.0],"n":[2]}}""")) }
    var tripReply: (String) -> Reply = { Reply(404) }
    var pageReply: () -> Reply = { Reply(200, JSONObject("""{"trips":[]}""")) }
    var renameReply: () -> Reply = { Reply(200, JSONObject("""{"trip":{}}""")) }
    var gpxReply: () -> Reply = { Reply(200, null, null, "<gpx/>") }

    /** When set, the next lines answer waits for it: an answer that arrives late. */
    var holdLines: CompletableDeferred<Unit>? = null

    override suspend fun lines(
        token: String,
        box: Box,
        friends: Boolean,
        limit: Int,
    ): Reply {
        tokens += token
        linesAsked += box
        linesFriends += friends
        holdLines?.await()
        return linesReply()
    }

    override suspend fun heat(
        token: String,
        box: Box,
        z: Int,
        friends: Boolean,
    ): Reply {
        tokens += token
        heatAsked += box to z
        return heatReply()
    }

    override suspend fun trip(
        token: String,
        uuid: String,
        maxPoints: Int,
    ): Reply {
        tokens += token
        tripsAsked += uuid
        return tripReply(uuid)
    }

    /** The cursors the list was asked with, in order: null is the first page. */
    val cursors: MutableList<String?> = CopyOnWriteArrayList()

    /** The pages after the first, by the cursor that asks for them. */
    var nextPages: Map<String, () -> Reply> = emptyMap()

    override suspend fun page(
        token: String,
        cursor: String?,
    ): Reply {
        cursors += cursor
        return if (cursor == null) pageReply() else nextPages.getValue(cursor)()
    }

    override suspend fun rename(
        token: String,
        uuid: String,
        name: String,
    ): Reply {
        renamed += uuid to name
        return renameReply()
    }

    override suspend fun gpx(
        token: String,
        uuid: String,
    ): Reply = gpxReply()

    // ---- What friends shared, and a share read by its code
    var sharedTripsReply: () -> Reply = { Reply(200, JSONObject("""{"trips":[]}""")) }
    var seenReply: () -> Reply = { Reply(204) }
    var sharedReply: (String) -> Reply = { Reply(404) }
    var sharedGpxReply: (String) -> Reply = { Reply(404) }

    /** The order the shared list and the seen call were asked in: the seen call is only after the list was read. */
    val sharedOrder: MutableList<String> = CopyOnWriteArrayList()
    val sharedCodesAsked: MutableList<String> = CopyOnWriteArrayList()

    /** Whether each ghost read asked for the friends' lines: it never does, a friend's trip comes through the review's cut read. */
    val linesFriends: MutableList<Boolean> = CopyOnWriteArrayList()

    /** When set, the shared list waits for it: an answer that arrives late. */
    var holdShared: CompletableDeferred<Unit>? = null

    override suspend fun sharedTrips(token: String): Reply {
        tokens += token
        sharedOrder += "list"
        holdShared?.await()
        return sharedTripsReply()
    }

    override suspend fun markSharedSeen(token: String): Reply {
        tokens += token
        sharedOrder += "seen"
        return seenReply()
    }

    /** When set, a read by code waits for it: an answer that arrives late. */
    var holdSharedRead: CompletableDeferred<Unit>? = null

    override suspend fun shared(
        code: String,
        maxPoints: Int,
    ): Reply {
        sharedCodesAsked += code
        holdSharedRead?.await()
        return sharedReply(code)
    }

    override suspend fun sharedGpx(code: String): Reply {
        sharedCodesAsked += code
        return sharedGpxReply(code)
    }

    val asked: Int get() = linesAsked.size + heatAsked.size + tripsAsked.size
}

/** One shared trip as `GET trips/shared` lists it. */
fun sharedItem(
    uuid: String,
    owner: String = "Ola Nordmann",
    isNew: Boolean = true,
    name: String? = "Delt tur",
): JSONObject =
    JSONObject(
        """{"uuid":"$uuid","name":${if (name == null) "null" else "\"$name\""},"started_at_ms":1766052000000,"utc_offset_s":3600,
            "access":"friend","owner":{"name":"$owner","username":"olanordmann"},"shared_at":"2026-12-18T09:00:00.000Z",
            "new":$isNew,"cut":{"start_m":200,"end_m":200,"empty":false},"gpx":false,
            "totals":{"distance_m":8123.4}}""",
    )

/**
 * A trip in the same list with nothing left between its hidden ends, as the server sends it (`tests/sharing.rs`, "too short to show"):
 * no start, no end and no box, and totals that count no point.
 */
fun emptySharedItem(
    uuid: String,
    owner: String = "Ola Nordmann",
    isNew: Boolean = true,
    name: String? = "Kort tur",
): JSONObject =
    sharedItem(uuid, owner, isNew, name).apply {
        remove("started_at_ms")
        if (name == null) remove("name")
        put("cut", JSONObject().put("start_m", 200).put("end_m", 200).put("empty", true))
        put("totals", JSONObject().put("distance_m", 0).put("ascent_m", 0).put("point_count", 0))
    }

/** The cut trip a friend or a code reads (`GET trips/{uuid}`, `GET shared/{code}`): the numbers of the cut and the sharer. */
fun sharedTripBody(
    uuid: String,
    access: String = "friend",
    owner: String = "Ola Nordmann",
    gpx: Boolean = true,
    points: Int = 5,
    hide: Int = 200,
    empty: Boolean = false,
): JSONObject {
    val body = tripBody(uuid, points, access)
    body.getJSONObject("trip").apply {
        put("owner", JSONObject().put("name", owner))
        put("gpx", gpx)
        put("cut", JSONObject().put("start_m", hide).put("end_m", hide).put("empty", empty))
    }
    return body
}

fun sharedBody(vararg items: JSONObject): JSONObject = JSONObject().put("trips", org.json.JSONArray(items.toList()))

/** A ghost as the server writes it. */
fun ghostJson(
    uuid: String,
    startedAtMs: Long,
    name: String? = "Tur $uuid",
    from: Pair<Double, Double> = 10.0 to 60.0,
): JSONObject {
    val (lon, lat) = from
    val line = "[[$lon,$lat],[${lon + 0.01},${lat + 0.01}]]"
    val nameJson = if (name == null) "null" else "\"$name\""
    return JSONObject(
        """{"type":"Feature","properties":{"uuid":"$uuid","name":$nameJson,"started_at_ms":$startedAtMs,"distance_m":1500},
            "geometry":{"type":"MultiLineString","coordinates":[$line]}}""",
    )
}

fun linesBody(vararg features: JSONObject): JSONObject {
    val array = org.json.JSONArray()
    features.forEach { array.put(it) }
    return JSONObject().put("type", "FeatureCollection").put("features", array)
}

/** A trip as `GET trips/{uuid}` has it: [points] places along a line, in one segment. */
fun tripBody(
    uuid: String,
    points: Int = 5,
    access: String = "owner",
    name: String? = "Fjelltur",
    offsetS: Int = 0,
): JSONObject {
    fun list(value: (Int) -> Double) = (0 until points).joinToString(",") { value(it).toString() }
    return JSONObject(
        """{"trip":{"uuid":"$uuid","name":${if (name == null) "null" else "\"$name\""},"started_at_ms":1000,"ended_at_ms":2000,
            "utc_offset_s":$offsetS,
            "access":"$access","totals":{"distance_m":1200.5,"ascent_m":40.0,"duration_s":600.0}},
            "track":{"lon":[${list {
            10.0 + it * 0.001
        }}],"lat":[${list { 60.0 + it * 0.001 }}],"ele":[${list { 100.0 + it }}],"starts":[0]}}""",
    )
}

/** The model's world as a test makes it. */
class FakeTripsDeps(
    override val api: BrowseApi,
    override val cache: TripsCache = MemoryTripsCache(),
    /** What is written down as owed: shared by two of these, it is what a restart finds. */
    owedStore: OwedStore = MemoryOwed(),
) : TripsDeps {
    var login: Login? = Login("tok-a1", "a1")
    override val owed = Owed(owedStore, MemoryStores().walks, cache, { login }, { now() }, Dispatchers.Unconfined)
    var isWalking = false
    var place: LatLon? = null
    var hiddenZones: List<Zone>? = emptyList()
    var gone: Set<String> = emptySet()
    var tracks = true
    var choices: Map<String, Boolean> = emptyMap()
    var heat = false
    var heatFriends = false
    var clock = 1_000_000L
    var device: List<DeviceTrip> = emptyList()
    var points: Map<String, List<DevicePoint>> = emptyMap()
    val deleted = mutableListOf<String>()
    var followStarted = 0
    var followStopped = 0
    var followStarts = true

    /** What happens just before the service is asked. */
    var beforeStart: () -> Unit = {}
    val order = mutableListOf<String>()

    val statisticsCleared = mutableListOf<Owner>()

    override suspend fun forgetStatistics(owner: Owner) {
        statisticsCleared += owner
    }

    override suspend fun login(): Login? = login

    override fun walking() = isWalking

    override fun position() = place

    override suspend fun zones() = hiddenZones

    override suspend fun discarded(owner: Owner) = gone

    override fun settings() = TripsSettings(TrackVisibility(tracks, choices), heat, heatFriends)

    override fun now() = clock

    override suspend fun deviceTrips(owner: Owner) = device.filter { true }

    /** How many times a trip's places were read from the device: the originals of a walk are not read again for every answer. */
    var pointReads = 0

    override suspend fun devicePoints(
        owner: Owner,
        uuid: String,
    ): List<DevicePoint> {
        pointReads++
        return points[uuid].orEmpty()
    }

    val followRenames = mutableListOf<Pair<String, String>>()

    /** How many times the menu's count of shared trips was told it went. */
    var sharedSeenCount = 0

    override fun sharedSeen() {
        sharedSeenCount++
    }

    override fun followRenamed(
        uuid: String,
        name: String,
    ) {
        followRenames += uuid to name
    }

    /** The tokens a `401` was told of. */
    val refusedTokens: MutableList<String> = CopyOnWriteArrayList()

    override suspend fun heard(
        token: String,
        reply: Reply,
    ) {
        if (reply.status == 401) refusedTokens += token
    }

    override suspend fun deleteSaved(uuid: String) {
        deleted += uuid
    }

    val renamedOnDevice = mutableListOf<Pair<String, String>>()

    override suspend fun renameDevice(
        uuid: String,
        name: String,
    ) {
        renamedOnDevice += uuid to name
    }

    override suspend fun startFollowing(): Boolean {
        // The service reads the route from the device alone: it must be there by the time the service is asked to start.
        order += if (cache.followed(owner) != null) "stored-then-service" else "service-without-route"
        followStarted++
        beforeStart()
        return followStarts
    }

    override fun stopFollowing() {
        followStopped++
    }

    val owner: Owner get() = login?.owner ?: Owners.GUEST
}

fun view(
    west: Double = 10.0,
    south: Double = 60.0,
    east: Double = 10.2,
    north: Double = 60.1,
    zoom: Double = 12.0,
) = SettledView(Box(west, south, east, north), zoom)
