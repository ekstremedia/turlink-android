package no.turlink.app.sync

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities

/** The default network as a flow ([NetworkGate.watch]): what the late note (R46) hears of losing it and getting it back. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConnectionWatchTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val manager = app.getSystemService(ConnectivityManager::class.java)

    private fun capabilities(vararg has: Int): NetworkCapabilities =
        ShadowNetworkCapabilities.newInstance().also { made -> has.forEach { shadowOf(made).addCapability(it) } }

    @Test
    fun `an unchecked network is not online, and only the network in use can be lost`() =
        runTest {
            val heard = mutableListOf<Connection>()
            val job = launch(UnconfinedTestDispatcher(testScheduler)) { NetworkGate.watch(app).toList(heard) }
            val callback = shadowOf(manager).networkCallbacks.single()
            val wifi = ShadowNetwork.newInstance(101)
            val old = ShadowNetwork.newInstance(102)
            heard.clear()

            callback.onCapabilitiesChanged(
                wifi,
                capabilities(NetworkCapabilities.NET_CAPABILITY_INTERNET, NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
            )
            callback.onCapabilitiesChanged(
                wifi,
                capabilities(
                    NetworkCapabilities.NET_CAPABILITY_INTERNET,
                    NetworkCapabilities.NET_CAPABILITY_VALIDATED,
                    NetworkCapabilities.NET_CAPABILITY_NOT_METERED,
                ),
            )
            // The network that was handed over from is reported lost after its successor.
            callback.onLost(old)
            callback.onLost(wifi)

            assertEquals(
                listOf(
                    Connection(online = false, metered = false),
                    Connection(online = true, metered = false),
                    Connection.NONE,
                ),
                heard,
            )
            job.cancel()
            testScheduler.runCurrent()
            assertEquals(emptySet<ConnectivityManager.NetworkCallback>(), shadowOf(manager).networkCallbacks)
        }
}
