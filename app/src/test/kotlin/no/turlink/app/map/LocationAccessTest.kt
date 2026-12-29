package no.turlink.app.map

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The permission flow as a state machine (R17): precise location first; what a press does in each state; the two extra
 * permissions (notifications, activity recognition) asked once, after location, and never a reason not to record.
 */
class LocationAccessTest {
    @Test
    fun `precise location granted is granted, whatever else`() {
        assertEquals(LocationAccess.GRANTED, LocationAccess.of(fine = true, coarse = true, asked = false, canExplain = false))
        assertEquals(LocationAccess.GRANTED, LocationAccess.of(fine = true, coarse = false, asked = true, canExplain = true))
    }

    @Test
    fun `before the first question it is not asked`() {
        assertEquals(LocationAccess.NOT_ASKED, LocationAccess.of(fine = false, coarse = false, asked = false, canExplain = false))
    }

    @Test
    fun `refused once, with the system still willing to ask, the app explains first`() {
        assertEquals(LocationAccess.RATIONALE, LocationAccess.of(fine = false, coarse = false, asked = true, canExplain = true))
    }

    @Test
    fun `refused and the system will not ask again is blocked, and the way back is the app's settings`() {
        assertEquals(LocationAccess.BLOCKED, LocationAccess.of(fine = false, coarse = false, asked = true, canExplain = false))
    }

    @Test
    fun `approximate location alone is not enough to record, and is treated as a refusal of the precise one`() {
        assertEquals(LocationAccess.RATIONALE, LocationAccess.of(fine = false, coarse = true, asked = true, canExplain = true))
        assertEquals(LocationAccess.BLOCKED, LocationAccess.of(fine = false, coarse = true, asked = true, canExplain = false))
    }

    @Test
    fun `a press of Record starts, asks, explains or says how to allow, by the state`() {
        assertEquals(PermissionStep.PROCEED, LocationAccess.GRANTED.onPress())
        assertEquals(PermissionStep.ASK, LocationAccess.NOT_ASKED.onPress())
        assertEquals(PermissionStep.EXPLAIN, LocationAccess.RATIONALE.onPress())
        assertEquals(PermissionStep.OPEN_SETTINGS, LocationAccess.BLOCKED.onPress())
    }

    /** The questions of a first Record that counts steps, unless said otherwise. */
    private fun extras(
        sdk: Int = 34,
        records: Boolean = true,
        wantsSteps: Boolean = true,
        granted: Boolean = false,
        notificationsAsked: Boolean = false,
        activityAsked: Boolean = false,
    ) = ExtraPermissions.toAsk(sdk, records, wantsSteps, granted, granted, notificationsAsked, activityAsked)

    @Test
    fun `the extra permissions are asked once, only where they matter and only if not given`() {
        val notifications = "android.permission.POST_NOTIFICATIONS"
        val activity = "android.permission.ACTIVITY_RECOGNITION"
        assertEquals(listOf(notifications, activity), extras())

        // Asked before: never again, a refusal stands. Each is remembered by itself.
        assertEquals(emptyList<String>(), extras(notificationsAsked = true, activityAsked = true))
        assertEquals(listOf(activity), extras(notificationsAsked = true))
        // Following records nothing and counts no steps.
        assertEquals(listOf(notifications), extras(records = false))
        // Steps switched off: the activity permission has no use.
        assertEquals(listOf(notifications), extras(wantsSteps = false))
        // Before Android 13 there is no notification permission; before 10 no activity permission.
        assertEquals(listOf(activity), extras(sdk = 31))
        assertEquals(emptyList<String>(), extras(sdk = 28))
        // Both given: nothing to ask.
        assertEquals(emptyList<String>(), extras(granted = true))
    }
}
