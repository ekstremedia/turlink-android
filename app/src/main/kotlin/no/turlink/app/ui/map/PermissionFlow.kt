package no.turlink.app.ui.map

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import no.turlink.app.map.ExtraPermissions
import no.turlink.app.map.LocationAccess
import no.turlink.app.map.PermissionStep
import no.turlink.app.recording.SensorKey
import no.turlink.app.ui.LocalInFront

private const val PREFS = "map_ui"
private const val ASKED_LOCATION = "asked_location"
private const val ASKED_NOTIFICATIONS = "asked_notifications"
private const val ASKED_ACTIVITY = "asked_activity"

/** Written by the versions that asked for both at once, at Record or at Follow: both count as asked. */
private const val ASKED_EXTRAS = "asked_extras"

/** What a permission is asked for, and so what its answer goes on to. */
internal enum class AfterPermission { RECORD, LOCATE, RESTORE, FOLLOW, FOLLOW_SHARED, FOLLOW_ROUTE }

/** An answer of the system that has not been gone on with yet. */
private enum class Answered { LOCATION, EXTRAS }

/** The map's way through the system's permission questions. */
internal class PermissionFlow(
    /** The precise location may be read. */
    val granted: Boolean,
    /** A button that needs the location was pressed: ask for what is missing, then do it. */
    val press: (AfterPermission) -> Unit,
    /** "Allow" on the permission pane: asks the system for what was being done, or ([restore]) to take up the walk that waits. */
    val again: (restore: Boolean) -> Unit,
)

/**
 * The permission questions of the map (R17): the location at the first start and for Record, Locate and Follow, then the
 * notifications (Record and Follow) and the step counter (Record). [walkAsk]: "Walk the same trip" came from a shared trip's screen
 * and is asked for as Follow is.
 */
@Composable
internal fun rememberPermissionFlow(
    model: MapScreenModel,
    sensors: Set<SensorKey>,
    walkAsk: Boolean,
): PermissionFlow {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val inFront = LocalInFront.current
    val prefs = remember { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    var after by rememberSaveable { mutableStateOf<AfterPermission?>(null) }
    var granted by remember { mutableStateOf(hasFine(context)) }

    fun access(): LocationAccess {
        val fine = hasFine(context)
        val coarse = isGranted(context, Manifest.permission.ACCESS_COARSE_LOCATION)
        val explain =
            activity != null &&
                ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.ACCESS_FINE_LOCATION)
        return LocationAccess.of(fine, coarse, asked = prefs.getBoolean(ASKED_LOCATION, false), canExplain = explain)
    }

    fun proceed(what: AfterPermission?) {
        when (what) {
            AfterPermission.RECORD -> model.requestRecord()
            AfterPermission.LOCATE -> model.locate()
            AfterPermission.RESTORE -> model.restoreIfRunning()
            AfterPermission.FOLLOW ->
                model.browse.state.value.review
                    ?.uuid
                    ?.let(model::startFollow)
            AfterPermission.FOLLOW_SHARED -> model.followShared()
            AfterPermission.FOLLOW_ROUTE -> model.routes.finder.follow()
            null -> Unit
        }
    }

    // An answer can come when another screen has come over the map. It is noted at once, and gone on with only in front: nothing is
    // asked over another screen, and no walk starts from behind one.
    var waiting by rememberSaveable { mutableStateOf<Answered?>(null) }

    // A question is out until its answer is here, also over an activity that is made anew: the system takes one at a time.
    var asking by rememberSaveable { mutableStateOf(false) }

    val extrasLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
            val edit = prefs.edit()
            if (ExtraPermissions.NOTIFICATIONS in answers) edit.putBoolean(ASKED_NOTIFICATIONS, true)
            if (ExtraPermissions.ACTIVITY in answers) edit.putBoolean(ASKED_ACTIVITY, true)
            edit.apply()
            asking = false
            waiting = Answered.EXTRAS
        }

    fun afterLocation(what: AfterPermission) {
        val before = prefs.getBoolean(ASKED_EXTRAS, false)
        val needed =
            ExtraPermissions.toAsk(
                sdk = Build.VERSION.SDK_INT,
                records = what == AfterPermission.RECORD,
                wantsSteps = SensorKey.STEPS in sensors,
                notificationsGranted = isGranted(context, ExtraPermissions.NOTIFICATIONS),
                activityGranted = isGranted(context, ExtraPermissions.ACTIVITY),
                notificationsAsked = before || prefs.getBoolean(ASKED_NOTIFICATIONS, false),
                activityAsked = before || prefs.getBoolean(ASKED_ACTIVITY, false),
            )
        // Following shows its progress as a notification as well: the notification permission is asked at the first Follow, as at Record.
        val follows = what == AfterPermission.FOLLOW || what == AfterPermission.FOLLOW_SHARED || what == AfterPermission.FOLLOW_ROUTE
        val shows = what == AfterPermission.RECORD || follows
        if (shows && needed.isNotEmpty()) {
            after = what
            asking = true
            extrasLauncher.launch(needed.toTypedArray())
        } else {
            proceed(what)
            if (follows) after = null
        }
    }

    val locationLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            prefs.edit().putBoolean(ASKED_LOCATION, true).apply()
            asking = false
            waiting = Answered.LOCATION
        }

    fun askLocation() {
        asking = true
        locationLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }

    fun locationAnswered() {
        granted = hasFine(context)
        model.setPermission(null)
        val what = after
        if (what != null && granted) {
            afterLocation(what)
        } else if (what != null) {
            val blocked = access() == LocationAccess.BLOCKED
            model.setPermission(if (blocked) PermissionNote.SETTINGS else PermissionNote.EXPLAIN)
        }
        // A refusal ends the walk of a shared trip that was asked for: its code is forgotten, not kept for a later press. Anything
        // else that was being done is kept, for the pane's "Allow".
        if (what == AfterPermission.FOLLOW_SHARED && !granted) {
            model.dropWalkShared()
            after = null
        }
    }

    // Goes on with [what], null for the location alone. [explained]: what was just pressed said what the location is for.
    fun goOn(
        what: AfterPermission?,
        explained: Boolean,
    ) {
        // The person's own choice goes before a link's walk, also one that waits or whose code is being read: said at the press,
        // before a permission is asked or a route's line is read. Another line to follow takes the place of their own walk too,
        // which would otherwise be taken up afterwards and replace it; Record and Locate leave that one waiting.
        when (what) {
            AfterPermission.RECORD, AfterPermission.LOCATE -> model.dropLinkWalk()
            AfterPermission.FOLLOW, AfterPermission.FOLLOW_ROUTE -> model.dropWalkShared()
            AfterPermission.FOLLOW_SHARED, AfterPermission.RESTORE, null -> Unit
        }
        after = what
        when (access().onPress(explained)) {
            PermissionStep.PROCEED -> {
                granted = true
                what?.let(::afterLocation)
                if (what == AfterPermission.LOCATE) after = null
            }
            PermissionStep.ASK -> askLocation()
            PermissionStep.EXPLAIN -> model.setPermission(PermissionNote.EXPLAIN)
            PermissionStep.OPEN_SETTINGS -> model.setPermission(PermissionNote.SETTINGS)
        }
    }

    fun press(what: AfterPermission) = goOn(what, explained = what == AfterPermission.FOLLOW_SHARED && model.ui.value.walkExplained)

    // "Walk the same trip" is acted on as a press of Follow. Not while a question is out or its answer waits: the walk's own
    // goes on with it, and after another one the press is owed. This effect is declared before the two below: they run after
    // it when the map comes in front, so it finds an answer still waiting, and the start's question finds the walk's out.
    var walkOwed by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(walkAsk, inFront) {
        if (!walkAsk || !inFront) return@LaunchedEffect
        if (asking || waiting != null) {
            if (after != AfterPermission.FOLLOW_SHARED) walkOwed = true
        } else {
            press(AfterPermission.FOLLOW_SHARED)
        }
    }

    LaunchedEffect(waiting, inFront) {
        val answer = waiting ?: return@LaunchedEffect
        if (!inFront) return@LaunchedEffect
        waiting = null
        when (answer) {
            Answered.LOCATION -> locationAnswered()
            Answered.EXTRAS -> {
                // A refusal of these never stops the recording.
                proceed(after)
                after = null
            }
        }
        // Only when the answer is gone on with altogether, and has not led to another question.
        if (walkOwed && !asking) {
            walkOwed = false
            if (walkAsk) press(AfterPermission.FOLLOW_SHARED)
        }
    }

    // R17: location is asked at the first start (once).
    LaunchedEffect(inFront) {
        if (!inFront) return@LaunchedEffect
        // It may have been given or taken back while another screen was in front.
        granted = hasFine(context)
        // A question that is out is the one: the start's neither doubles it nor takes its press away.
        if (!asking && LocationAccess.shouldAskAtStart(access(), prefs.getBoolean(ASKED_LOCATION, false))) {
            after = null
            askLocation()
        }
    }

    // The phone's own settings, where the pane sends the person, lie over the whole app and not over the map alone: what was given
    // there is seen on the way back.
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // A question of the system pauses the app too, and its own answer is gone on with above.
            if (asking || waiting != null) return@repeatOnLifecycle
            granted = hasFine(context)
            if (!granted || model.ui.value.permission == null) return@repeatOnLifecycle
            model.setPermission(null)
            // Nothing is recorded, located or followed because the person came back. Only the walk of a shared trip still waits
            // on the screen, and goes on.
            after = null
            if (model.ui.value.walkAsk) press(AfterPermission.FOLLOW_SHARED)
        }
    }

    return PermissionFlow(
        granted = granted,
        press = ::press,
        again = { restore ->
            // The pane has said why, so the system is asked at once, and for what was being done only. With nothing kept (a shared
            // walk that ended with its refusal) "Allow" gives the location and starts nothing: never a recording nobody asked for.
            val what = if (restore) AfterPermission.RESTORE else after
            model.setPermission(null)
            goOn(what, explained = true)
        },
    )
}

/** Whether the precise location may be read now. */
internal fun hasFine(context: Context): Boolean = isGranted(context, Manifest.permission.ACCESS_FINE_LOCATION)

private fun isGranted(
    context: Context,
    permission: String,
): Boolean = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
