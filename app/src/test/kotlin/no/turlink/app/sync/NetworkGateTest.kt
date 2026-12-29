package no.turlink.app.sync

import no.turlink.app.recording.UploadNetwork
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Decision 25: "mobile data or Wi-Fi only". The table of what the in-process gate lets through. */
class NetworkGateTest {
    private fun allows(
        setting: UploadNetwork,
        online: Boolean,
        metered: Boolean,
    ) = NetworkGate.allows(setting, online, metered)

    @Test
    fun `any network lets both through, and offline nothing`() {
        assertTrue(allows(UploadNetwork.ANY, online = true, metered = true))
        assertTrue(allows(UploadNetwork.ANY, online = true, metered = false))
        assertFalse(allows(UploadNetwork.ANY, online = false, metered = true))
        assertFalse(allows(UploadNetwork.ANY, online = false, metered = false))
    }

    @Test
    fun `Wi-Fi only lets an unmetered network through and mobile data never`() {
        assertTrue(allows(UploadNetwork.WIFI, online = true, metered = false))
        assertFalse(allows(UploadNetwork.WIFI, online = true, metered = true))
        assertFalse(allows(UploadNetwork.WIFI, online = false, metered = false))
        assertFalse(allows(UploadNetwork.WIFI, online = false, metered = true))
    }

    @Test
    fun `a connection is usable by the same table`() {
        val mobile = Connection(online = true, metered = true)
        assertTrue(mobile.usable(UploadNetwork.ANY))
        assertFalse(mobile.usable(UploadNetwork.WIFI))
        assertFalse(Connection.NONE.usable(UploadNetwork.ANY))
    }
}
