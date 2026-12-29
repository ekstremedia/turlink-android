package no.turlink.app.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import no.turlink.app.R

/*
 * The web's typefaces, bundled (SIL OFL, `assets/licences`; D62): DM Sans 400 and 700 for text, buttons, numbers and panel
 * titles, Manrope 700 for the brand and headings. Nothing is fetched. A weight in between is drawn with the nearer of the
 * two, as the browser does it.
 */

/** The text face. These files have tabular digits, which [figures] asks for. */
val DmSans =
    FontFamily(
        Font(R.font.dm_sans_regular, FontWeight.Normal),
        Font(R.font.dm_sans_bold, FontWeight.Bold),
    )

/** The face of the brand and the headings, in its one weight. */
val Manrope = FontFamily(Font(R.font.manrope_bold, FontWeight.Bold))

/** A heading as the web sets one (`h1, h2, h3, .brand` of `base.css`): Manrope, drawn a little tight. */
private fun TextStyle.heading() = copy(fontFamily = Manrope, fontWeight = FontWeight.Bold, letterSpacing = (-0.033).em)

/** Words as the web sets them: DM Sans with no tracking of Material's own. */
private fun TextStyle.text() = copy(fontFamily = DmSans, letterSpacing = 0.sp)

/** A title of a panel over the map, which the web sets in the words' own face and not the display one. */
fun TextStyle.words() = copy(fontFamily = DmSans, fontWeight = FontWeight.Bold, letterSpacing = 0.sp)

/**
 * A name that may go to the next line after a hyphen in it ("Juvvasshytta-" and "Styggebrean"). Android by itself never does: it puts the
 * hyphen first on the next line, or cuts the word.
 */
fun String.breaksAtHyphens(): String = replace(IN_A_NAME, "-\u200B")

private val IN_A_NAME = Regex("""(?<=\p{L})-(?=\p{L})""")

/** A number that is read: DM Sans, as the web sets its figures. A number that changes is given to it as [tabular]. */
fun TextStyle.figures() = copy(fontFamily = DmSans, letterSpacing = 0.sp)

/**
 * [value] with every digit as wide as the next, so that nothing beside a running number moves. Asked of the digits alone:
 * DM Sans's `tnum` also widens the colon and the comma, which leaves "00 : 12" full of holes.
 */
fun tabular(value: String): AnnotatedString =
    buildAnnotatedString {
        append(value)
        value.forEachIndexed { at, c -> if (c.isDigit()) addStyle(SpanStyle(fontFeatureSettings = "tnum"), at, at + 1) }
    }

/** Material's scale in the two faces: its sizes and line heights are kept. */
val TurLinkTypography: Typography =
    Typography().run {
        copy(
            displayLarge = displayLarge.heading(),
            displayMedium = displayMedium.heading(),
            displaySmall = displaySmall.heading(),
            headlineLarge = headlineLarge.heading(),
            headlineMedium = headlineMedium.heading(),
            headlineSmall = headlineSmall.heading(),
            titleLarge = titleLarge.heading(),
            titleMedium = titleMedium.heading(),
            titleSmall = titleSmall.heading(),
            bodyLarge = bodyLarge.text(),
            bodyMedium = bodyMedium.text(),
            bodySmall = bodySmall.text(),
            // Buttons, which the web sets in 700.
            labelLarge = labelLarge.text().copy(fontWeight = FontWeight.Bold),
            labelMedium = labelMedium.text(),
            labelSmall = labelSmall.text(),
        )
    }
