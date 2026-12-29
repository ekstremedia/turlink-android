package no.turlink.app.recording.service

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The service leaves its questions to the dialogs only while the map is really in front (R13, R14). */
class RecordingHostTest {
    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @After
    fun reset() = RecordingHost.setVisible(false)

    @Test
    fun `the map is in front from the activity's start to its stop`() {
        val owner = Owner()
        val release = RecordingHost.trackLifecycle(owner.lifecycle)
        assertFalse(RecordingHost.visible.value)

        owner.registry.currentState = Lifecycle.State.STARTED
        assertTrue(RecordingHost.visible.value)

        owner.registry.currentState = Lifecycle.State.CREATED
        assertFalse(RecordingHost.visible.value)
        release()
    }

    @Test
    fun `a map that leaves the screen for Settings is no longer in front, though the activity still is`() {
        val owner = Owner()
        owner.registry.currentState = Lifecycle.State.RESUMED
        val release = RecordingHost.trackLifecycle(owner.lifecycle)
        assertTrue(RecordingHost.visible.value)

        // The map composable leaves the composition: the activity is still started, but nobody sees the dialogs.
        release()

        assertFalse("the questions would be swallowed with no dialog to show them", RecordingHost.visible.value)
        owner.registry.currentState = Lifecycle.State.STARTED
        assertFalse("a released tracker must not listen any more", RecordingHost.visible.value)
    }
}
