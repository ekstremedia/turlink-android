package no.turlink.app.ui.theme

import androidx.annotation.DrawableRes
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import no.turlink.app.R

/**
 * The look the person chose in the device settings (System, Light or Dark), for every screen: set once at the root of the app, read
 * as the default of [TurLinkForestTheme]. Null (no choice made known) means the system's.
 */
val LocalAppDark = compositionLocalOf<Boolean?> { null }

/**
 * What lies behind the phone's clock and its symbols, where it is something else than the app's own ground: the map, once the header has made
 * room for it. The app sets their colour by it.
 */
class StatusGround {
    /** Null while the app's own ground is there. */
    var dark by mutableStateOf<Boolean?>(null)
}

val LocalStatusGround = staticCompositionLocalOf { StatusGround() }

/*
 * Shared colours from the website's resources/css/tokens.css: forest green and
 * amber. Each value is the token named beside it. CSS writes #RRGGBBAA, Compose 0xAARRGGBB.
 */
private val ForestDarkColors =
    darkColorScheme(
        primary = Color(0xFFFFBF5C), // --primary
        onPrimary = Color(0xFF102319), // --primary-text
        primaryContainer = Color(0xFF17392F), // --raised
        onPrimaryContainer = Color(0xFFF5F8F2), // --ink
        secondary = Color(0xFFFFC162), // --accent
        onSecondary = Color(0xFF102319), // --primary-text
        secondaryContainer = Color(0xFF17392F), // --raised
        onSecondaryContainer = Color(0xFFF5F8F2), // --ink
        tertiary = Color(0xFF8CDBB3), // --positive
        onTertiary = Color(0xFF102319), // --primary-text
        background = Color(0xFF081F19), // --base
        onBackground = Color(0xFFF5F8F2), // --ink
        surface = Color(0xFF102C24), // --surface
        onSurface = Color(0xFFF5F8F2), // --ink
        surfaceVariant = Color(0xFF17392F), // --raised
        onSurfaceVariant = Color(0xFFB0C6BA), // --muted
        surfaceContainerLowest = Color(0xFF081F19), // --base
        surfaceContainerLow = Color(0xFF102C24), // --surface
        surfaceContainer = Color(0xFF102C24), // --surface
        surfaceContainerHigh = Color(0xFF102C24), // --surface: Material's dialogs have the ground of the sheets and cards
        surfaceContainerHighest = Color(0xFF17392F), // --raised
        outline = Color(0x49FFFFFF), // --edge
        outlineVariant = Color(0x22FFFFFF), // --line
        error = Color(0xFFFFAAA6), // --danger
        onError = Color(0xFF1B0907), // --on-danger
        errorContainer = Color(0xFF17392F), // --raised
        onErrorContainer = Color(0xFFFFAAA6), // --danger
        tertiaryContainer = Color(0xFF17392F), // --raised
        onTertiaryContainer = Color(0xFFF5F8F2), // --ink
        inverseSurface = Color(0xFFF5F8F2), // --ink
        inverseOnSurface = Color(0xFF081F19), // --base
        inversePrimary = Color(0xFF12553F), // the light theme's --primary
        surfaceDim = Color(0xFF081F19), // --base
        surfaceBright = Color(0xFF17392F), // --raised
        surfaceTint = Color(0xFF102C24), // --surface: no tint of the accent over a raised pane
    )

private val ForestLightColors =
    lightColorScheme(
        primary = Color(0xFF12553F), // --primary
        onPrimary = Color(0xFFFFFFFF), // --primary-text
        primaryContainer = Color(0xFFE4EDE2), // --raised
        onPrimaryContainer = Color(0xFF102F26), // --ink
        secondary = Color(0xFF12634A), // --accent
        onSecondary = Color(0xFFFFFFFF), // --primary-text
        secondaryContainer = Color(0xFFE4EDE2), // --raised
        onSecondaryContainer = Color(0xFF102F26), // --ink
        tertiary = Color(0xFF236644), // --positive
        onTertiary = Color(0xFFFFFFFF), // --primary-text
        background = Color(0xFFE9F0E8), // --base
        onBackground = Color(0xFF102F26), // --ink
        surface = Color(0xFFF6F9F1), // --surface
        onSurface = Color(0xFF102F26), // --ink
        surfaceVariant = Color(0xFFE4EDE2), // --raised
        onSurfaceVariant = Color(0xFF425F53), // --muted
        surfaceContainerLowest = Color(0xFFE9F0E8), // --base
        surfaceContainerLow = Color(0xFFF6F9F1), // --surface
        surfaceContainer = Color(0xFFF6F9F1), // --surface
        surfaceContainerHigh = Color(0xFFF6F9F1), // --surface: Material's dialogs have the ground of the sheets and cards
        surfaceContainerHighest = Color(0xFFE4EDE2), // --raised
        outline = Color(0x60254636), // --edge
        outlineVariant = Color(0x29153E30), // --line
        error = Color(0xFFAA2923), // --danger
        onError = Color(0xFFFFFFFF), // --on-danger
        errorContainer = Color(0xFFE4EDE2), // --raised
        onErrorContainer = Color(0xFFAA2923), // --danger
        tertiaryContainer = Color(0xFFE4EDE2), // --raised
        onTertiaryContainer = Color(0xFF102F26), // --ink
        inverseSurface = Color(0xFF102F26), // --ink
        inverseOnSurface = Color(0xFFE9F0E8), // --base
        inversePrimary = Color(0xFFFFBF5C), // the dark theme's --primary
        surfaceDim = Color(0xFFE9F0E8), // --base
        surfaceBright = Color(0xFFF6F9F1), // --surface
        surfaceTint = Color(0xFFF6F9F1), // --surface: no tint of the accent over a raised pane
    )

/** The corner radius of the design's buttons, fields and panels (`--radius`). */
val ForestCornerRadius = 12.dp

/**
 * The app's look, the web's ("The shared look" in the server repository's `docs/map-screen.md`): the colours of `tokens.css` in both
 * themes, its two typefaces, and the few colours Material's scheme has no role for ([LocalLook]).
 *
 * Follows the choice made in the device settings, and the system's dark or light setting while that is "System".
 */
@Composable
fun TurLinkForestTheme(
    darkTheme: Boolean = LocalAppDark.current ?: isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalLook provides if (darkTheme) DarkLook else LightLook) {
        MaterialTheme(
            colorScheme = if (darkTheme) ForestDarkColors else ForestLightColors,
            typography = TurLinkTypography,
            // Material's menus and fields, which else have corners of their own.
            shapes = Shapes(extraSmall = ButtonShape),
            content = content,
        )
    }
}

/** Those of the web's colours that Material's scheme has no role for. */
@Immutable
data class LookColors(
    /** The mark of the logo (`--brand`), and the notch cut into it (`--logo-cut`). */
    val brand: Color,
    val logoCut: Color,
    /** The ground under a row or a button that is chosen (`--selected`), drawn over the surface. */
    val selected: Color,
    /** The track of a switch that is off (`--faint`). */
    val faint: Color,
    /** The border of a form field, which is all that shows where it is (`--field-edge`). */
    val fieldEdge: Color,
    /** The landscape photograph behind the account pages (`--land`): dusk in the dark, morning in the light. */
    @param:DrawableRes val land: Int,
    val dark: Boolean,
)

internal val DarkLook =
    LookColors(
        brand = Color(0xFFFFBF5C),
        logoCut = Color(0xFF0E251A),
        selected = Color(0x1CFFBF5C),
        faint = Color(0xFF93AFA2),
        fieldEdge = Color(0x60FFFFFF),
        land = R.drawable.land_dusk,
        dark = true,
    )

internal val LightLook =
    LookColors(
        brand = Color(0xFF116344),
        logoCut = Color(0xFFEDF4ED),
        selected = Color(0x1F228561),
        faint = Color(0xFF526E62),
        fieldEdge = Color(0xA0254636),
        land = R.drawable.land_morning,
        dark = false,
    )

/** The [LookColors] of the theme in force; set by [TurLinkForestTheme]. */
val LocalLook = staticCompositionLocalOf { DarkLook }

/** The two schemes, for the test that holds them to the web's colours and their contrast. */
internal val ForestSchemes: Pair<ColorScheme, ColorScheme>
    get() = ForestDarkColors to ForestLightColors
