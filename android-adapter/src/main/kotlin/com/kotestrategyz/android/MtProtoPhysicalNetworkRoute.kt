package com.kotestrategyz.android

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.LinkProperties
import java.net.InetAddress
import java.net.Socket

/**
 * Explicit physical-network binding for MTProto DIRECT_ONLY/AUTO routes.
 *
 * Prefer Android's active default network when it is a validated physical
 * network. If Android's default is a VPN, or it is not usable, fall back only
 * when exactly one validated physical network exists. Never guess between
 * concurrent Wi-Fi/cellular underlays.
 */
internal class MtProtoPhysicalNetworkRoute(
    private val connectivity: ConnectivityManager,
    private val network: Network,
) {
    /** Stable identity of the exact Android Network captured by this route binding. */
    val networkIdentity: String get() = network.networkHandle.toString()
    fun resolveHost(host: String): Array<InetAddress> {
        requireStillSelectedAndValidated()
        val addresses = network.getAllByName(host)
        if (addresses.isEmpty()) throw java.net.UnknownHostException("MTPROTO_DIRECT_DNS_EMPTY")
        // DNS can complete after Android has switched its default physical route.
        requireStillSelectedAndValidated()
        return addresses
    }

    fun bindSocket(socket: Socket): Boolean = runCatching {
        requireStillSelectedAndValidated()
        network.bindSocket(socket)
        true
    }.getOrElse { false }

    fun verifySocketSource(socket: Socket): Boolean {
        requireStillSelectedAndValidated()
        val source = socket.localAddress ?: return false
        if (source.isAnyLocalAddress || source.isLoopbackAddress) return false
        val linkProperties: LinkProperties = connectivity.getLinkProperties(network) ?: return false
        val sourceMatches = linkProperties.linkAddresses.any { it.address == source }
        // Re-check after reading LinkProperties so a handover during verification
        // cannot make an old Network look like the current route.
        requireStillSelectedAndValidated()
        return sourceMatches
    }

    /** IPv6 is admitted only when this exact validated Network has a global address and default route. */
    fun supportsIpv6(): Boolean = runCatching {
        requireStillSelectedAndValidated()
        val properties = connectivity.getLinkProperties(network)
            ?: throw java.io.IOException("MTPROTO_DIRECT_LINK_PROPERTIES_UNAVAILABLE")
        val hasGlobalAddress = properties.linkAddresses.any { linkAddress ->
            val address = linkAddress.address
            address is java.net.Inet6Address && !address.isLinkLocalAddress && !address.isLoopbackAddress
        }
        val hasDefaultRoute = properties.routes.any { route ->
            route.destination.address is java.net.Inet6Address && route.destination.prefixLength == 0
        }
        hasGlobalAddress && hasDefaultRoute && runCatching { requireStillSelectedAndValidated() }.isSuccess
    }.getOrDefault(false)

    fun isReady(): Boolean = runCatching { requireStillSelectedAndValidated(); true }.getOrDefault(false)

    /** Safe diagnostics: no local IP addresses or user data are emitted. */
    fun diagnosticDetails(): Map<String, String> {
        val caps = connectivity.getNetworkCapabilities(network)
        val transport = when {
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> "wifi"
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> "cellular"
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> "ethernet"
            else -> "unknown"
        }
        return mapOf(
            "network_handle" to network.networkHandle.toString(),
            "transport" to transport,
            "validated" to (caps != null && isValidatedPhysical(caps)).toString(),
        )
    }

    private fun requireStillSelectedAndValidated() {
        // A DIRECT route is sticky: once bound, another validated Network becoming
        // Android's default must not invalidate sockets already bound to this one.
        // Only loss or loss of physical/validated capabilities invalidates the binding.
        val caps = connectivity.getNetworkCapabilities(network)
            ?: throw java.io.IOException("MTPROTO_DIRECT_NETWORK_LOST")
        if (!isValidatedPhysical(caps)) {
            throw java.io.IOException("MTPROTO_DIRECT_NETWORK_NOT_VALIDATED")
        }
    }

    companion object {
        fun selectDefaultValidated(
            connectivity: ConnectivityManager,
            preferredNetworkHandle: Long? = null,
        ): MtProtoPhysicalNetworkRoute {
            @Suppress("DEPRECATION")
            val androidNetworks = connectivity.allNetworks
            val active = connectivity.activeNetwork
            val candidates = androidNetworks.mapNotNull { candidate ->
                val caps = connectivity.getNetworkCapabilities(candidate) ?: return@mapNotNull null
                val transport = when {
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> com.kotestrategyz.core.MtProtoPhysicalTransport.WIFI
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> com.kotestrategyz.core.MtProtoPhysicalTransport.CELLULAR
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> com.kotestrategyz.core.MtProtoPhysicalTransport.ETHERNET
                    else -> com.kotestrategyz.core.MtProtoPhysicalTransport.OTHER
                }
                com.kotestrategyz.core.MtProtoDirectNetworkCandidate(
                    networkHandle = candidate.networkHandle,
                    transport = transport,
                    validated = isValidatedPhysical(caps),
                    vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
                    active = candidate == active,
                )
            }
            val selected = com.kotestrategyz.core.MtProtoDirectNetworkSelectionPolicy.select(
                candidates,
                preferredNetworkHandle,
            ) ?: throw java.io.IOException("MTPROTO_DIRECT_NETWORK_UNAVAILABLE")
            val network = androidNetworks.firstOrNull { it.networkHandle == selected.networkHandle }
                ?: active?.takeIf { it.networkHandle == selected.networkHandle }
                ?: throw java.io.IOException("MTPROTO_DIRECT_NETWORK_UNAVAILABLE")
            return MtProtoPhysicalNetworkRoute(connectivity, network)
        }

        private fun isValidatedPhysical(caps: NetworkCapabilities): Boolean =
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
    }
}
