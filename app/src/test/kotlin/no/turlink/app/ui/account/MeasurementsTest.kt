package no.turlink.app.ui.account

import no.turlink.app.account.Measurement
import no.turlink.app.account.SettingName
import no.turlink.app.account.SettingsPatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** PATCH me takes optional measurements in the same ranges and precision as the web profile. */
class MeasurementsTest {
    @Test
    fun `accept a single decimal with either separator and inclusive limits`() {
        for (text in listOf("72,5", "72.5", " 72,5 ")) {
            assertEquals(SettingsPatch(weightKg = Measurement(72.5)), measurementPatch(SettingName.Weight, text))
        }
        for (kg in listOf(10.0, 500.0)) {
            assertEquals(SettingsPatch(weightKg = Measurement(kg)), measurementPatch(SettingName.Weight, kg.toString()))
        }
        for (text in listOf("9,9", "500.1", "50.00", "72,", "1e2", "+50", "NaN", "a", "4 0")) {
            assertNull(text, measurementPatch(SettingName.Weight, text))
        }
    }

    @Test
    fun `height is in whole centimetres and only empty input clears either value`() {
        for (cm in listOf(50, 280)) {
            assertEquals(SettingsPatch(heightCm = Measurement(cm)), measurementPatch(SettingName.Height, cm.toString()))
        }
        for (text in listOf("49", "281", "172.0", "175,5", "-1", "1.5e2", "ab")) {
            assertNull(text, measurementPatch(SettingName.Height, text))
        }
        assertEquals(SettingsPatch(heightCm = Measurement(null)), measurementPatch(SettingName.Height, " "))
        assertEquals(SettingsPatch(weightKg = Measurement(null)), measurementPatch(SettingName.Weight, ""))
    }
}
