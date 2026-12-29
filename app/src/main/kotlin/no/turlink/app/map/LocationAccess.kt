package no.turlink.app.map

/** Where the location permission stands, as far as the screen can tell. */
enum class LocationAccess {
    /** Precise location is allowed. */
    GRANTED,

    /** Never asked. */
    NOT_ASKED,

    /** Refused once and the system will still show its question: the app says why it asks first. */
    RATIONALE,

    /** Refused and the system will not ask again (or approximate only, which cannot record): the way back is the app's settings. */
    BLOCKED,
    ;

    /**
     * What a press of Record (or Locate) does in this state. [explained]: what was just pressed said what the location is for (a
     * link's "Follow", the explaining pane's "Allow"), so the system's question comes at once and not after that pane again.
     */
    fun onPress(explained: Boolean = false): PermissionStep =
        when (this) {
            GRANTED -> PermissionStep.PROCEED
            NOT_ASKED -> PermissionStep.ASK
            RATIONALE -> if (explained) PermissionStep.ASK else PermissionStep.EXPLAIN
            BLOCKED -> PermissionStep.OPEN_SETTINGS
        }

    companion object {
        /**
         * R17: location is asked **at the first start** of the app, once. The states that follow a refusal stay as built (a press
         * explains, or opens the settings); the start itself never asks again, so a person who said no is not nagged.
         */
        fun shouldAskAtStart(
            access: LocationAccess,
            askedBefore: Boolean,
        ): Boolean = access == NOT_ASKED && !askedBefore

        /**
         * [fine] and [coarse] are what the system says is granted; [asked] is whether the app has asked before; [canExplain] is
         * `shouldShowRequestPermissionRationale`. **Approximate location alone is a refusal of the precise one**: a trip recorded
         * on a 3 km grid is not a trip, so the app asks for the precise one again instead of recording with it.
         */
        @Suppress("UNUSED_PARAMETER")
        fun of(
            fine: Boolean,
            coarse: Boolean,
            asked: Boolean,
            canExplain: Boolean,
        ): LocationAccess =
            when {
                fine -> GRANTED
                !asked && !coarse -> NOT_ASKED
                canExplain -> RATIONALE
                else -> BLOCKED
            }
    }
}

/** The step a press of Record takes for a [LocationAccess]. */
enum class PermissionStep { PROCEED, ASK, EXPLAIN, OPEN_SETTINGS }

/**
 * The permissions asked after location (R17): notifications (Android 13 and later, so the recording's or following's notification can
 * be seen) and activity recognition (Android 10 and later, for the step counter, **so only for a recording**: following counts no
 * steps). **Each is asked once**, and remembered by itself, so that a Follow leaves the step counter's question for the first Record.
 * A refusal stands and is never a reason not to record. Neither is asked before location has been settled.
 */
object ExtraPermissions {
    const val NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"
    const val ACTIVITY = "android.permission.ACTIVITY_RECOGNITION"

    private const val SDK_ACTIVITY_PERMISSION = 29
    private const val SDK_NOTIFICATION_PERMISSION = 33

    /** [records] is whether the press records a walk; [wantsSteps] is the step sensor's switch. */
    fun toAsk(
        sdk: Int,
        records: Boolean,
        wantsSteps: Boolean,
        notificationsGranted: Boolean,
        activityGranted: Boolean,
        notificationsAsked: Boolean,
        activityAsked: Boolean,
    ): List<String> =
        buildList {
            if (sdk >= SDK_NOTIFICATION_PERMISSION && !notificationsGranted && !notificationsAsked) add(NOTIFICATIONS)
            if (sdk >= SDK_ACTIVITY_PERMISSION && records && wantsSteps && !activityGranted && !activityAsked) add(ACTIVITY)
        }
}
