package com.kotestrategyz.android

import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import java.net.Inet4Address
import java.net.Inet6Address

enum class AndroidNetworkKind { WIFI, CELLULAR, ETHERNET, OTHER }

data class NetworkSnapshot(
    val networkId: Int,
    val kind: AndroidNetworkKind,
    val hasIpv4: Boolean,
    val hasIpv6: Boolean,
    val hasInternetCapability: Boolean,
    val validated: Boolean
) {
    companion object {
        internal fun from(
            network: Network,
            capabilities: NetworkCapabilities,
            links: LinkProperties?
        ): NetworkSnapshot {
            val addresses = links?.linkAddresses?.map { it.address }.orEmpty()
            val kind = when {
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> AndroidNetworkKind.WIFI
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> AndroidNetworkKind.CELLULAR
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> AndroidNetworkKind.ETHERNET
                else -> AndroidNetworkKind.OTHER
            }
            return NetworkSnapshot(
                networkId = network.hashCode(),
                kind = kind,
                hasIpv4 = addresses.any { it is Inet4Address && !it.isLinkLocalAddress },
                hasIpv6 = addresses.any { it is Inet6Address && !it.isLinkLocalAddress },
                hasInternetCapability = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
                validated = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                    capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            )
        }
    }
}

/**
 * Observes networks that advertise Internet capability. It does not change VPN routes,
 * force an IP family, or reconnect the VPN; callers decide what action is safe.
 */
class KoteNetworkMonitor(
    private val connectivity: ConnectivityManager,
    private val onNetworkObserved: (Network) -> Unit = {},
    private val onChanged: (List<NetworkSnapshot>) -> Unit
) : AutoCloseable {
    private val lock = Any()
    private val current = LinkedHashMap<Int, NetworkSnapshot>()
    private var registered = false

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = refresh(network)
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) =
            refresh(network)
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) =
            refresh(network)

        override fun onLost(network: Network) {
            val snapshot = synchronized(lock) {
                current.remove(network.hashCode())
                current.values.toList()
            }
            onChanged(snapshot)
        }
    }

    fun start() {
        synchronized(lock) {
            if (registered) return
            val request = android.net.NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            connectivity.registerNetworkCallback(request, callback)
            registered = true
        }
    }

    private fun refresh(network: Network) {
        val capabilities = connectivity.getNetworkCapabilities(network) ?: return
        val links = connectivity.getLinkProperties(network)
        val snapshot = NetworkSnapshot.from(network, capabilities, links)
        val all = synchronized(lock) {
            current[snapshot.networkId] = snapshot
            current.values.toList()
        }
        onNetworkObserved(network)
        onChanged(all)
    }

    override fun close() {
        synchronized(lock) {
            if (!registered) return
            try {
                connectivity.unregisterNetworkCallback(callback)
            } finally {
                registered = false
                current.clear()
            }
        }
        onChanged(emptyList())
    }
}
