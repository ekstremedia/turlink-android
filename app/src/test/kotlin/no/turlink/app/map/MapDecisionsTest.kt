package no.turlink.app.map

import no.turlink.app.R
import no.turlink.app.recording.Fix
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.Phase
import no.turlink.app.recording.RecorderError
import no.turlink.app.recording.ThemeChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The small decisions of the map screen that do not need a screen: written once, pinned here. */
class MapDecisionsTest {
    // The theme (R25): the person's choice wins over the system's, everywhere.
    @Test
    fun `the theme setting decides, and System follows the phone`() {
        assertTrue(Appearance.dark(ThemeChoice.DARK, systemDark = false))
        assertFalse(Appearance.dark(ThemeChoice.LIGHT, systemDark = true))
        assertTrue(Appearance.dark(ThemeChoice.SYSTEM, systemDark = true))
        assertFalse(Appearance.dark(ThemeChoice.SYSTEM, systemDark = false))
    }

    // The permission at the first start (R17).
    @Test
    fun `location is asked at the first start once, and never again by the start itself`() {
        assertTrue(LocationAccess.shouldAskAtStart(LocationAccess.NOT_ASKED, askedBefore = false))
        assertFalse(LocationAccess.shouldAskAtStart(LocationAccess.NOT_ASKED, askedBefore = true))
        assertFalse(LocationAccess.shouldAskAtStart(LocationAccess.GRANTED, askedBefore = false))
        // The denied and the rationale states stay as they were built: a press explains, the start does not nag.
        assertFalse(LocationAccess.shouldAskAtStart(LocationAccess.RATIONALE, askedBefore = false))
        assertFalse(LocationAccess.shouldAskAtStart(LocationAccess.BLOCKED, askedBefore = false))
    }

    // A link's "Follow" said what the location is for: the pane that would say it again is skipped.
    @Test
    fun `a press that already said why goes straight to the system's question`() {
        assertEquals(PermissionStep.EXPLAIN, LocationAccess.RATIONALE.onPress())
        assertEquals(PermissionStep.ASK, LocationAccess.RATIONALE.onPress(explained = true))
        assertEquals(PermissionStep.ASK, LocationAccess.NOT_ASKED.onPress(explained = true))
        assertEquals(PermissionStep.PROCEED, LocationAccess.GRANTED.onPress(explained = true))
        assertEquals(PermissionStep.OPEN_SETTINGS, LocationAccess.BLOCKED.onPress(explained = true))
    }

    // One reader of the position at a time.
    @Test
    fun `the screen's own position reader stops while a walk is recorded, the service's fixes give the dot`() {
        assertTrue(OwnPosition.sourceWanted(Phase.IDLE, granted = true))
        assertTrue(OwnPosition.sourceWanted(Phase.PAUSED, granted = true))
        assertFalse(OwnPosition.sourceWanted(Phase.RECORDING, granted = true))
        assertFalse(OwnPosition.sourceWanted(Phase.IDLE, granted = false))
    }

    @Test
    fun `a fix of the walk makes the dot, with its accuracy and direction`() {
        val dot = OwnPosition.fromFix(Fix(t = 1, lat = 60.5, lon = 10.5, hAcc = 7.0, bearing = 90.0))
        assertEquals(LatLon(60.5, 10.5), dot.at)
        assertEquals(7.0, dot.accuracyM!!, 0.0)
        assertEquals(90.0, dot.bearingDeg!!, 0.0)
    }

    // The questions (R13, R14, R34).
    @Test
    fun `the pause reminder is not shown behind the finish dialog, so Back hits the right one`() {
        assertTrue(Questions.reminderOpen(Phase.PAUSED, reminder = true, finishOpen = false))
        assertFalse(Questions.reminderOpen(Phase.PAUSED, reminder = true, finishOpen = true))
        assertFalse(Questions.reminderOpen(Phase.RECORDING, reminder = true, finishOpen = false))
        assertFalse(Questions.reminderOpen(Phase.PAUSED, reminder = false, finishOpen = false))
    }

    @Test
    fun `logging out asks first while a walk exists, and not otherwise`() {
        assertTrue(Questions.logoutAsksFirst(Phase.RECORDING))
        assertTrue(Questions.logoutAsksFirst(Phase.PAUSED))
        assertTrue(Questions.logoutAsksFirst(Phase.RESUME))
        assertFalse(Questions.logoutAsksFirst(Phase.IDLE))
    }

    @Test
    fun `a position that cannot be had shows its note and keeps the state, a permission that is gone shows its own`() {
        val note = Questions.errorNote(RecorderError.UNAVAILABLE)
        assertEquals("map-note-no-position", note?.tag)
        assertEquals(R.string.map_note_no_position, note?.text)
        assertEquals("map-permission-note", Questions.errorNote(RecorderError.DENIED)?.tag)
        assertEquals("map-note-storage", Questions.errorNote(RecorderError.STORAGE)?.tag)
        assertNull(Questions.errorNote(null))
    }

    // Taking a walk up again after a kill (R15).
    @Test
    fun `a walk that is running is taken up once, and not again while that start is under way`() {
        var now = 1_000L
        val gate = RestoreGate { now }

        assertEquals(RestoreGate.Step.START, gate.decide(permission = true, recorderLive = false, walkRunning = true))
        // The cold start from the Resume notification asks twice (the activity's intent and the screen).
        assertEquals(RestoreGate.Step.SKIP, gate.decide(permission = true, recorderLive = false, walkRunning = true))
        now += RestoreGate.WINDOW_MS + 1
        assertEquals("a start that never came up may be tried again", RestoreGate.Step.START, gate.decide(true, false, true))
    }

    // The two looks run on the IO threads at the same moment (the activity's intent and the screen's first look).
    @Test
    fun `looks at the same moment still start the walk once`() {
        repeat(50) {
            val gate = RestoreGate { 1_000L }
            val ready = java.util.concurrent.CountDownLatch(1)
            val results = java.util.concurrent.ConcurrentLinkedQueue<RestoreGate.Step>()
            val threads =
                List(8) {
                    Thread {
                        ready.await()
                        results.add(gate.decide(permission = true, recorderLive = false, walkRunning = true))
                    }.also { it.start() }
                }
            ready.countDown()
            threads.forEach { it.join() }
            assertEquals("starts: $results", 1, results.count { it == RestoreGate.Step.START })
        }
    }

    @Test
    fun `nothing is restored with a live recorder or no walk, and the permission is asked for before the service starts`() {
        val gate = RestoreGate { 0 }
        assertEquals(RestoreGate.Step.SKIP, gate.decide(permission = true, recorderLive = true, walkRunning = true))
        assertEquals(RestoreGate.Step.SKIP, gate.decide(permission = true, recorderLive = false, walkRunning = false))
        assertEquals(RestoreGate.Step.NEEDS_PERMISSION, gate.decide(permission = false, recorderLive = false, walkRunning = true))
        // Asking for the permission did not use the start up.
        assertEquals(RestoreGate.Step.START, gate.decide(permission = true, recorderLive = false, walkRunning = true))
    }

    // The zones are drawn while a zone is placed (R20).
    @Test
    fun `the hidden zones are on the map only while one is being placed`() {
        assertTrue(ZoneDrawing.shown(placing = true))
        assertFalse(ZoneDrawing.shown(placing = false))
    }
}
