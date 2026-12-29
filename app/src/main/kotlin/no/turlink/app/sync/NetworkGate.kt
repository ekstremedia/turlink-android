package no.turlink.app.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import no.turlink.app.recording.UploadNetwork

/** The phone's default network as far as the upload cares. */
data class Connection(
    val online: Boolean,
    val metered: Boolean,
) {
    /** Whether the upload may use it with the person's choice [setting] ([NetworkGate.allows]). */
    fun usable(setting: UploadNetwork): Boolean = NetworkGate.allows(setting, online, metered)

    companion object {
        /** No network at all. */
        val NONE = Connection(online = false, metered = false)
    }
}

/**
 * Whether the network the phone is on is one the person lets the upload use (decision 25: "mobile data or Wi-Fi only"). The
 * worker's constraint says the same to the system ([UploadScheduler]); this is the in-process question the foreground service's
 * rounds ask, so that a walk is not sent over mobile data the moment the person said Wi-Fi only.
 */
object NetworkGate {
    /** Pure, so that the rule is tested: Wi-Fi only means a network that is not metered (Wi-Fi, ethernet), never mobile data. */
    fun allows(
        setting: UploadNetwork,
        online: Boolean,
        metered: Boolean,
    ): Boolean = online && (setting == UploadNetwork.ANY || !metered)

    /**
     * Whether the phone is online on a network the person does not allow ("Wi-Fi only" on mobile data). No network at all is not
     * that: it passes, and a live sharing waits for it within its lease (D72).
     */
    fun barred(
        context: Context,
        setting: UploadNetwork,
    ): Boolean {
        if (setting == UploadNetwork.ANY) return false
        val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return false
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork ?: return false) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && metered(capabilities)
    }

    /** The phone's active network against [setting]. Offline is never allowed (a round would only fail and back off). */
    fun allows(
        context: Context,
        setting: UploadNetwork,
    ): Boolean {
        val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return false
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork ?: return false) ?: return false
        val online = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        return allows(setting, online, metered(capabilities))
    }

    /**
     * The default network as it is now and each time it changes, told by the system (nothing is polled). Online here means a
     * network the system has **checked** reaches the internet: the late note (R46) says nothing on a Wi-Fi that only shows its
     * own sign-in page.
     */
    fun watch(context: Context): Flow<Connection> =
        callbackFlow {
            val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java)
            if (manager == null) {
                trySend(Connection.NONE)
                awaitClose()
                return@callbackFlow
            }
            var current = manager.activeNetwork
            // Asked at once: with no network at all the callback below is never called.
            trySend(connection(current?.let(manager::getNetworkCapabilities)))
            val callback =
                object : ConnectivityManager.NetworkCallback() {
                    override fun onCapabilitiesChanged(
                        network: Network,
                        capabilities: NetworkCapabilities,
                    ) {
                        current = network
                        trySend(connection(capabilities))
                    }

                    override fun onLost(network: Network) {
                        // At a hand-over the one that was left may be reported lost after its successor was told of.
                        if (current == null || current == network) trySend(Connection.NONE)
                    }
                }
            manager.registerDefaultNetworkCallback(callback)
            awaitClose { manager.unregisterNetworkCallback(callback) }
        }.conflate()
            .distinctUntilChanged()

    private fun connection(capabilities: NetworkCapabilities?): Connection =
        if (capabilities == null) {
            Connection.NONE
        } else {
            Connection(
                online =
                    capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                metered = metered(capabilities),
            )
        }

    private fun metered(capabilities: NetworkCapabilities): Boolean =
        !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
}
