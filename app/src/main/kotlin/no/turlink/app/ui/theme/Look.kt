package no.turlink.app.ui.theme

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import no.turlink.app.R

/*
 * The parts of the web's look that more than one screen draws: an icon, the logo's mark and a switch.
 */

/**
 * The danger levels' colours, the web's `--warning-*` (`map-tokens.css`): the same in both themes, for they are the scale NVE
 * and MET colour by. A level is never told by its colour alone: its number or its words stand with it.
 */
object WarningColors {
    private val levels =
        listOf(Color(0xFF6AAA32), Color(0xFFF0C000), Color(0xFFE56A00), Color(0xFFC8161D), Color(0xFF4A0A10))

    /** The colour of level 1 to 5; grey for not assessed (0) and for unknown (null). */
    fun of(level: Int?): Color = levels.getOrNull((level ?: 0) - 1) ?: Color(0xFFC3CBC7)

    /** What is written on [of]: white on the two darkest. */
    fun on(level: Int?): Color = if (level == 4 || level == 5) Color(0xFFFFFFFF) else Color(0xFF10291F)
}

/**
 * One of the web's icons (`R.drawable.ic_web_*`, written by `scripts/sync-web-icons.mjs`), at its 20 dp. Decoration only, as
 * on the web: the control it sits in carries the name a screen reader hears.
 */
@Composable
fun WebIcon(
    @DrawableRes id: Int,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
    size: Dp = 20.dp,
) {
    Icon(painter = painterResource(id), contentDescription = null, modifier = modifier.size(size), tint = tint)
}

/** The logo's mark (the web's `BrandMark`): the ridge and trail in the brand colour, its notch over them. */
@Composable
fun BrandMark(modifier: Modifier = Modifier) {
    val size = Modifier.size(width = 28.dp, height = 22.4.dp)
    Box(modifier) {
        Icon(painterResource(R.drawable.ic_brand), contentDescription = null, modifier = size, tint = LocalLook.current.brand)
        Icon(painterResource(R.drawable.ic_brand_cut), contentDescription = null, modifier = size, tint = LocalLook.current.logoCut)
    }
}

/** The web's switch: a faint track with a knob of the page's colour, green when it is on. It takes no press of its own. */
@Composable
fun TurLinkSwitch(
    checked: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val on = MaterialTheme.colorScheme.tertiary
    val off = LocalLook.current.faint
    val knob = MaterialTheme.colorScheme.background
    Switch(
        checked = checked,
        onCheckedChange = null,
        enabled = enabled,
        modifier = modifier,
        colors =
            SwitchDefaults.colors(
                checkedThumbColor = knob,
                checkedTrackColor = on,
                checkedBorderColor = on,
                uncheckedThumbColor = knob,
                uncheckedTrackColor = off,
                uncheckedBorderColor = off,
            ),
    )
}
