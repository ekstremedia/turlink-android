package no.turlink.app.ui.map

import android.app.Application
import android.graphics.Bitmap
import no.turlink.app.routes.RoutePin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
                val width = if (kind == RoutePin.Kind.PROFILE) 60 else 120
                assertEquals(width, picture.width)
                assertEquals("a corner", 0, picture.getPixel(0, 0))
                val middle = width / 2
                val inner = width / 4 until width * 3 / 4
                val white = android.graphics.Color.WHITE
                assertTrue("the sign of $kind", inner.any { x -> inner.any { y -> picture.getPixel(x, y) == white } })
                if (kind in listOf(RoutePin.Kind.DANGER, RoutePin.Kind.CAUTION, RoutePin.Kind.OWN)) {
                    assertEquals("the sign of $kind", white, picture.getPixel(middle, middle))
                }
                File("build/warnings-pictures").apply { mkdirs() }.resolve("route-pin-${kind.name.lowercase()}.png").outputStream().use {
                    picture.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
                kind to picture.getPixel(width / 2, width * 5 / 6)
            }
        val reports = discs.toMap()
        val colours = listOf(RoutePin.Kind.DANGER, RoutePin.Kind.CAUTION, RoutePin.Kind.OWN).map { reports.getValue(it) }
        assertEquals("told apart by colour too", colours.size, colours.distinct().size)
    }
}
