package no.turlink.app.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import no.turlink.app.ui.map.MapColours
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * "The shared look" of the website's `docs/map-screen.md` (D62): its colours and faces are the app's, and what is written in them
 * can be read in both themes.
 */
class LookTest {
    private val dark = ForestSchemes.first
    private val light = ForestSchemes.second

    /** WCAG's contrast of two opaque colours. */
    private fun contrast(
        a: Color,
        b: Color,
    ): Float {
        val (high, low) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (high + 0.05f) / (low + 0.05f)
    }

    private fun words(
        scheme: ColorScheme,
        look: LookColors,
    ): Map<String, Pair<Color, Color>> =
        mapOf(
            "ink on the page" to (scheme.onBackground to scheme.background),
            "ink on a pane" to (scheme.onSurface to scheme.surface),
            "ink on a raised pane" to (scheme.onSurface to scheme.surfaceVariant),
            "muted on a pane" to (scheme.onSurfaceVariant to scheme.surface),
            "muted on a raised pane" to (scheme.onSurfaceVariant to scheme.surfaceVariant),
            "accent on a pane" to (scheme.secondary to scheme.surface),
            "accent on the chosen ground" to (scheme.secondary to look.selected.compositeOver(scheme.surface)),
            "words on the primary button" to (scheme.onPrimary to scheme.primary),
            "the badge" to (scheme.onError to scheme.error),
            "danger on a pane" to (scheme.error to scheme.surface),
            "the snack bar" to (scheme.inverseOnSurface to scheme.inverseSurface),
            "Record trip" to (MapColours.RecordText to MapColours.RecordFill),
            "Finish" to (Color.White to MapColours.Recording),
        )

    @Test
    fun `every word is readable on its ground in both themes`() {
        listOf("dark" to words(dark, DarkLook), "light" to words(light, LightLook)).forEach { (theme, pairs) ->
            pairs.forEach { (name, pair) ->
                val ratio = contrast(pair.first, pair.second)
                assertTrue("$theme, $name: $ratio", ratio >= 4.5f)
            }
        }
    }

    @Test
    fun `a switch's knob and the mark are told from their ground`() {
        listOf("dark" to (dark to DarkLook), "light" to (light to LightLook)).forEach { (theme, pair) ->
            val (scheme, look) = pair
            assertTrue("$theme, off", contrast(scheme.background, look.faint) >= 3f)
            assertTrue("$theme, on", contrast(scheme.background, scheme.tertiary) >= 3f)
            assertTrue("$theme, mark", contrast(look.brand, scheme.surface) >= 3f)
        }
    }

    @Test
    fun `the bars and panels are the web's tokens in each theme`() {
        // --base, --surface, --raised, --ink, --muted, --accent of tokens.css.
        assertEquals(
            listOf(0xFF081F19, 0xFF102C24, 0xFF17392F, 0xFFF5F8F2, 0xFFB0C6BA, 0xFFFFC162).map { Color(it) },
            with(dark) { listOf(background, surface, surfaceVariant, onSurface, onSurfaceVariant, secondary) },
        )
        assertEquals(
            listOf(0xFFE9F0E8, 0xFFF6F9F1, 0xFFE4EDE2, 0xFF102F26, 0xFF425F53, 0xFF12634A).map { Color(it) },
            with(light) { listOf(background, surface, surfaceVariant, onSurface, onSurfaceVariant, secondary) },
        )
    }

    @Test
    fun `no role of either scheme is left at Material's own purple`() {
        listOf(dark, light).forEach { scheme ->
            val roles =
                with(scheme) {
                    listOf(tertiaryContainer, errorContainer, inverseSurface, inversePrimary, surfaceTint, surfaceBright, surfaceDim)
                }
            roles.forEach { assertTrue("$it is a green, an amber or a red", it.blue <= maxOf(it.red, it.green)) }
        }
    }

    @Test
    fun `headings are set in Manrope and everything else in DM Sans`() {
        val heads: List<TextStyle> =
            with(TurLinkTypography) { listOf(displaySmall, headlineMedium, titleLarge, titleMedium, titleSmall) }
        val rest: List<TextStyle> = with(TurLinkTypography) { listOf(bodyLarge, bodyMedium, bodySmall, labelLarge, labelSmall) }
        heads.forEach { assertEquals(Manrope, it.fontFamily) }
        rest.forEach { assertEquals(DmSans, it.fontFamily) }
        assertEquals(DmSans, TurLinkTypography.titleMedium.words().fontFamily)
        assertEquals(DmSans, TurLinkTypography.titleMedium.figures().fontFamily)
    }

    @Test
    fun `a running number keeps its digits as wide as each other and its marks as they are`() {
        val number = tabular("1:05 km")

        assertEquals("1:05 km", number.text)
        assertEquals(listOf(0 to 1, 2 to 3, 3 to 4), number.spanStyles.map { it.start to it.end })
        assertTrue(number.spanStyles.all { it.item.fontFeatureSettings == "tnum" })
    }

    @Test
    fun `the text face has the tabular digits that figures ask for, and each face its licence`() {
        listOf("dm_sans_regular", "dm_sans_bold").forEach { name ->
            val bytes = File("src/main/res/font/$name.ttf").readBytes()
            assertTrue("$name has tnum", String(bytes, Charsets.ISO_8859_1).contains("tnum"))
        }
        listOf("DM-Sans-OFL.txt", "Manrope-OFL.txt", "Lucide-ISC.txt").forEach {
            assertTrue("$it is bundled", File("src/main/assets/licences/$it").length() > 0)
        }
    }
}
