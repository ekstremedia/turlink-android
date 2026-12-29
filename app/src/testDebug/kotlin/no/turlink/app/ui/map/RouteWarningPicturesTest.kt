package no.turlink.app.ui.map

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The warnings in a route's preview, drawn for eyes (D62): in light and dark, on a narrow phone at normal and double text, on
 * its side and on a tablet. The pictures are left in `app/build/warnings-pictures/route-*`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp-xhdpi")
class RouteWarningPicturesTest : RouteWarningsHarness() {
    private fun pictures(name: String) {
        val folder = File("build/warnings-pictures").apply { mkdirs() }
        for (night in listOf(false, true)) {
            change { dark = night }
            idle(1000)
            val image = compose.onRoot().captureToImage().asAndroidBitmap()
            val theme = if (night) "dark" else "light"
            File(folder, "route-$name-$theme.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        change { dark = false }
    }

    private fun list(): SemanticsNodeInteraction =
        compose.onNode(hasScrollAction() and hasAnyAncestor(hasTestTag("route-preview")), useUnmergedTree = true)

    /** The list is pushed up by about what it shows. */
    private fun onwards() {
        list().performTouchInput { swipeUp(startY = height * 0.85f, endY = height * 0.15f, durationMillis = 600) }
        compose.waitForIdle()
        idle(1000)
    }

    /**
     * The preview of the western route with four warnings, from its head down to "Follow": each row is at least 48 dp and
     * nothing sticks out of the pane to the side.
     */
    private fun everyPart(size: String) {
        ground = true
        shapeless()
        warningsServed()
        screen()
        preview("west")
        pictures("$size-top")

        val pane = bounds("route-preview")
        list().performScrollToNode(hasTestTag("route-warned-toggle"))
        compose.onNodeWithTag("route-warned-toggle").performClick()
        compose.waitForIdle()
        idle(1000)
        val rows = compose.onAllNodesWithTag("route-warning")
        assertTrue("no rows", rows.fetchSemanticsNodes().isNotEmpty())
        for (at in rows.fetchSemanticsNodes().indices) rows[at].assertHeightIsAtLeast(48.dp)
        val section = bounds("route-warned")
        assertTrue("$section sticks out of $pane", section.left >= pane.left && section.right <= pane.right)
        pictures("$size-open")

        onwards()
        pictures("$size-further")
        list().performScrollToNode(hasTestTag("route-follow"))
        compose.waitForIdle()
        idle(1000)
        drawn("route-follow").assertIsDisplayed()
        pictures("$size-follow")
        list().performScrollToNode(hasTestTag("route-credit"))
        compose.waitForIdle()
        idle(1000)
        pictures("$size-foot")
    }

    @Test
    fun `on a narrow phone`() = everyPart("phone")

    @Test
    @Config(qualifiers = "nb-w360dp-h800dp-xhdpi", fontScale = 2f)
    fun `with double text`() {
        fontScale = 2f
        everyPart("large")
    }

    @Test
    @Config(qualifiers = "nb-w800dp-h360dp-land-xhdpi")
    fun `on its side`() = everyPart("side")

    @Test
    @Config(qualifiers = "nb-w840dp-h1200dp-xhdpi")
    fun `on a tablet`() = everyPart("tablet")

    @Test
    @Config(qualifiers = "es-w360dp-h800dp-xhdpi", fontScale = 2f)
    fun `in Spanish with double text`() {
        fontScale = 2f
        everyPart("spanish")
    }

    @Test
    fun `none along the whole line, and a coarse line`() {
        ground = true
        threeDays()
        warningsServed()
        screen()
        preview("none")
        pictures("phone-none")

        wholeStatus = 503
        change { model.routes.finder.back() }
        settle()
        preview("east")
        pictures("phone-lost")
    }

    @Test
    fun `while the warnings are not to be had`() {
        ground = true
        clock.ms = no.turlink.app.warnings.NOW
        warnings =
            object : no.turlink.app.warnings.WarningsApi by no.turlink.app.warnings.OfflineWarningsApi {
                override suspend fun list(etag: String?) =
                    no.turlink.app.sync
                        .Reply(503)
            }
        screen()
        preview("west")
        pictures("phone-unavailable")
    }
}
