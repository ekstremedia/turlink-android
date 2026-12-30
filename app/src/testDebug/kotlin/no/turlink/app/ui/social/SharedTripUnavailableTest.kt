package no.turlink.app.ui.social

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import no.turlink.app.R
import no.turlink.app.serverAnswer
import no.turlink.app.sync.Reply
import no.turlink.app.trips.FakeBrowseApi
import no.turlink.app.trips.OfflineBrowseApi
import no.turlink.app.trips.SharedLoad
import no.turlink.app.trips.SharedTripLoader
import no.turlink.app.ui.theme.LocalAppDark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs

/** GET shared/{code} (D36). A dead link has one illustrated message, and never a route or any personal data. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "nb-w360dp-h800dp-xhdpi")
class SharedTripUnavailableTest {
    @get:Rule
    val compose = createComposeRule()

    private var dark by mutableStateOf(false)
    private var backs = 0
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun screen(
        load: SharedLoad = SharedLoad.Gone,
        fontScale: Float = 1f,
    ) {
        val loader = SharedTripLoader(OfflineBrowseApi)
        compose.setContent {
            CompositionLocalProvider(
                LocalAppDark provides dark,
                LocalDensity provides Density(LocalDensity.current.density, fontScale),
            ) {
                SharedTripScreen(
                    code = "",
                    loader = loader,
                    kept = load,
                    onRead = { error("the answer is already here") },
                    onWalkSame = {},
                    onGpx = {},
                    onFlyover = {},
                    onBack = { backs++ },
                )
            }
        }
    }

    private fun picture(name: String) {
        val folder = File("build/shared-trip-pictures").apply { mkdirs() }
        val image = compose.onNodeWithTag("shared-page").captureToImage().asAndroidBitmap()
        File(folder, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun `the heart stands above the centred message and the contours fade away in either theme`() {
        screen()
        compose.onNodeWithTag("shared-route").assertDoesNotExist()
        compose.onNodeWithTag("shared-owner").assertDoesNotExist()
        compose.onNodeWithTag("shared-retry").assertDoesNotExist()
        val message = compose.onNodeWithTag("shared-unavailable")
        val title = compose.onNodeWithText(context.getString(R.string.share_page_unavailable_title))
        val bounds = message.fetchSemanticsNode().boundsInRoot
        val words = title.fetchSemanticsNode().boundsInRoot
        assertEquals(bounds.center.x, words.center.x, 1f)
        assertTrue(words.top > bounds.top + bounds.height * 0.4f)
        for (night in listOf(false, true)) {
            compose.runOnIdle { dark = night }
            picture(if (night) "dark" else "light")
            val image = message.captureToImage()
            val pixels = image.toPixelMap()
            val centre = image.height * 26 / 100
            val ground = pixels[0, image.height - 1].red

            fun contrast(y: Int) = (0 until image.width).maxOf { x -> abs(pixels[x, y].red - ground) }
            assertTrue("accent on the heart", contrast(centre) > 0.2f)
            assertTrue("contours above it", contrast(image.height / 10) > 0.04f)
            assertTrue("faded at the foot", contrast(image.height * 98 / 100) < 0.02f)
        }
    }

    @Test
    @Config(qualifiers = "es-w740dp-h360dp-land-xhdpi", fontScale = 2f)
    fun `large type can scroll to the end while Back stays in reach`() {
        screen(fontScale = 2f)
        picture("landscape-large")
        compose.onNodeWithText(context.getString(R.string.share_page_unavailable)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("shared-back").assertIsDisplayed().performClick()
        assertEquals(1, backs)
    }

    @Test
    fun `a read failure offers retry and does not declare the link dead`() {
        screen(SharedLoad.Failed)
        compose.onNodeWithTag("shared-unavailable").assertDoesNotExist()
        compose.onNodeWithTag("shared-retry").assertIsDisplayed()
    }

    @Test
    fun `a trip that is too short to show says so and offers nothing of it`() {
        val answer = serverAnswer("shared-link-empty")
        // The server says what the share allows, also of a file that would have no point in it.
        answer.getJSONObject("trip").put("gpx", true)
        val loader = SharedTripLoader(FakeBrowseApi().apply { sharedReply = { Reply(200, answer) } })
        screen(runBlocking { loader.load("ExampleCode0000000000x") })
        compose.onNodeWithTag("shared-owner").assertTextEquals("Delt av MARI Eksempel")
        compose.onNodeWithTag("shared-too-short").assertTextEquals(context.getString(R.string.share_page_too_short))
        listOf("shared-route", "shared-walk-same", "shared-flyover", "shared-gpx").forEach {
            compose.onNodeWithTag(it).assertDoesNotExist()
        }
    }
}
