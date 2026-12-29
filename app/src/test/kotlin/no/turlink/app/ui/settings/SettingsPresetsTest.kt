package no.turlink.app.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The choices the settings screen offers, and that a value the account already holds is never hidden
 * (the site and the other app can set any value the contract allows, not only these).
 */
class SettingsPresetsTest {
    @Test
    fun `the presets are the contract's`() {
        // docs/app-api.md in the server repository, "Settings": the choices of decision 26.
        assertEquals(listOf(0, 200, 500, 1000), HideEndsPresets)
        assertEquals(listOf(1, 7, 30, 90, 365), LinkDaysPresets)
    }

    @Test
    fun `a stored value that is a preset adds nothing`() {
        assertEquals(HideEndsPresets, withCurrent(HideEndsPresets, 500))
        assertEquals(LinkDaysPresets, withCurrent(LinkDaysPresets, null))
    }

    @Test
    fun `a stored value that is not a preset is shown, in its place`() {
        assertEquals(listOf(0, 200, 350, 500, 1000), withCurrent(HideEndsPresets, 350))
        assertEquals(listOf(1, 7, 14, 30, 90, 365), withCurrent(LinkDaysPresets, 14))
    }
}
