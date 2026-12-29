package no.turlink.app.account

import org.junit.Assert.assertEquals
import org.junit.Test

/** What a phone is called in the account's list: something its owner knows it by. */
class DeviceNameTest {
    @Test
    fun `a phone goes by the name it has in Android's settings`() {
        assertEquals("Galaxy S24", DeviceName.choose(" Galaxy S24 ", "samsung", "SM-S921B"))
    }

    @Test
    fun `without one it is the maker and the model, and the maker is said once`() {
        assertEquals("Samsung SM-S921B", DeviceName.choose(null, "samsung", "SM-S921B"))
        assertEquals("Google Pixel 9", DeviceName.choose("  ", "Google", "Pixel 9"))
        assertEquals("OnePlus 12", DeviceName.choose(null, "OnePlus", "OnePlus 12"))
        assertEquals("Pixel 9", DeviceName.choose(null, "", "Pixel 9"))
    }
}
