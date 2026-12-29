package no.turlink.app.ui.theme

import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** "Remove animations" (R43): the phone's animator duration scale at 0 makes everything switch at once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp")
class MotionRemovedTest {
    /**
     * The half that is Compose's own, pinned because the rest rests on it: the recomposer a window gets in the app reads the phone's
     * setting. (The Compose test rule brings a recomposer of its own that never does, so this is a plain activity.)
     */
    @Test
    fun `the recomposer of the app's window takes the phone's setting`() {
        val resolver = RuntimeEnvironment.getApplication().contentResolver
        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        var scale: MotionDurationScale? = null
        Robolectric.buildActivity(ComponentActivity::class.java).use { controller ->
            controller.setup().get().setContent {
                scale = rememberCompositionContext().effectCoroutineContext[MotionDurationScale]
            }
            assertEquals(0f, scale?.scaleFactor)
        }
    }

    /** The other half: at that scale, a pane and its movement, delays and all, are over in the next frames. */
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `at that scale a pane comes and goes at once, on the longest movement`() {
        var shown by mutableStateOf(false)
        val removed =
            object : MotionDurationScale {
                override val scaleFactor = 0f
            }
        runComposeUiTest(ComposeUiTestConfig(effectContext = removed)) {
            setContent {
                Box(Modifier.fillMaxSize()) {
                    MotionPane(
                        shown,
                        Motion.slideIn(Motion.Edge.RIGHT, Motion.screen(delayMillis = Motion.SCREEN_MS)),
                        Motion.slideOut(Motion.Edge.RIGHT, Motion.screen(delayMillis = Motion.SCREEN_MS)),
                        Modifier.align(Alignment.CenterEnd),
                    ) { Box(Modifier.size(80.dp).testTag("pane")) }
                }
            }
            mainClock.autoAdvance = false

            fun change(to: Boolean) {
                runOnUiThread {
                    shown = to
                    Snapshot.sendApplyNotifications()
                }
                // Far short of the shortest movement.
                repeat(FRAMES) { mainClock.advanceTimeByFrame() }
            }
            change(true)
            assertEquals(360.dp, onNodeWithTag("pane").getUnclippedBoundsInRoot().right)
            change(false)
            onNodeWithTag("pane", useUnmergedTree = true).assertDoesNotExist()
        }
    }

    private companion object {
        const val FRAMES = 3
    }
}
