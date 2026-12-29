package no.turlink.app.ui.map

import android.app.Application
import android.graphics.Bitmap
import no.turlink.app.routes.RoutePin
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The signs of what walkers wrote, as they are drawn on the map: a white sign on a disc of its own colour with a white rim. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class RoutePinPicturesTest {
    @Test
    fun `each sign is its own colour in the disc, white in the drawing, and leaves the corners clear`() {
        val discs =
            RoutePin.Kind.entries.map { kind ->
                val picture = pinBitmap(kind, density = 4f)
                assertEquals(120, picture.width)
                assertEquals("a corner", 0, picture.getPixel(0, 0))
                // The upright of the "!" both signs have.
                assertEquals("the sign of $kind", android.graphics.Color.WHITE, picture.getPixel(60, 60))
                File("build/warnings-pictures").apply { mkdirs() }.resolve("route-pin-${kind.name.lowercase()}.png").outputStream().use {
                    picture.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
                picture.getPixel(60, 100)
            }
        assertEquals("told apart by colour too", discs.size, discs.distinct().size)
    }
}
