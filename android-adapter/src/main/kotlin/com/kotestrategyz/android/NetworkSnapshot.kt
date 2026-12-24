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
    val validated: Boolean,
    val linkFingerprint: String = ""
) {
    companion object {
        /**
         * VPN transports are deliberately excluded. Probing a VpnService's
         * Network would measure the tunnel itself and can create a feedback loop
         * in the IPv4/IPv6 selector.
         */
        internal fun from(
            network: Network,
            capabilities: NetworkCapabilities,
            links: LinkProperties?
        ): NetworkSnapshot? {
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return null
            if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return null

            val addresses = links?.linkAddresses?.map { it.address }.orEmpty()
            val linkFingerprint = buildString {
                append(addresses.map { it.hostAddress }.sorted().joinToString(","))
                append("|dns:")
                append(links?.dnsServers?.map { it.hostAddress }?.sorted()?.joinToString(",").orEmpty())
            }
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
                hasInternetCapability = true,
                validated = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                    capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                linkFingerprint = linkFingerprint
            )
        }
    }
}

/**
 * Observes physical Internet-capable networks only. A network is sent to the
 * probe callback only after Android marks it VALIDATED, preventing DNS/TCP/TLS
 * checks during DHCP, captive-portal and handover transitions.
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

    /** Re-evaluate known networks periodically so saved mode changes take effect without a handover. */
    @Suppress("DEPRECATION")
    fun refreshAll() {
        connectivity.allNetworks.forEach(::refresh)
    }

    private fun refresh(network: Network) {
        val capabilities = connectivity.getNetworkCapabilities(network)
        if (capabilities == null) {
            remove(network)
            return
        }
        val snapshot = NetworkSnapshot.from(network, capabilities, connectivity.getLinkProperties(network))
        if (snapshot == null) {
            // Remove stale physical entries if this Network has transitioned
            // into a VPN transport or lost its Internet capability.
            remove(network)
            return
        }
        val all = synchronized(lock) {
            current[snapshot.networkId] = snapshot
            current.values.toList()
        }
        onChanged(all)
        if (snapshot.validated && (snapshot.hasIpv4 || snapshot.hasIpv6)) {
            onNetworkObserved(network)
        }
    }

    private fun remove(network: Network) {
        val all = synchronized(lock) {
            current.remove(network.hashCode())
            current.values.toList()
        }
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
