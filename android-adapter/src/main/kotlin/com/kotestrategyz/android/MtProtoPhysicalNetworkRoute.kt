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
    fun resolveHost(host: String): Array<InetAddress> {
        requireStillValidated()
        val addresses = network.getAllByName(host)
        if (addresses.isEmpty()) throw java.net.UnknownHostException("MTPROTO_DIRECT_DNS_EMPTY")
        return addresses
    }

    fun bindSocket(socket: Socket): Boolean = runCatching {
        requireStillValidated()
        network.bindSocket(socket)
        true
    }.getOrElse { false }

    fun verifySocketSource(socket: Socket): Boolean {
        requireStillValidated()
        val source = socket.localAddress ?: return false
        if (source.isAnyLocalAddress || source.isLoopbackAddress) return false
        val linkProperties: LinkProperties = connectivity.getLinkProperties(network) ?: return false
        return linkProperties.linkAddresses.any { it.address == source }
    }

    fun isReady(): Boolean = runCatching { requireStillValidated(); true }.getOrDefault(false)

    private fun requireStillValidated() {
        val caps = connectivity.getNetworkCapabilities(network)
            ?: throw java.io.IOException("MTPROTO_DIRECT_NETWORK_LOST")
        if (!isValidatedPhysical(caps)) throw java.io.IOException("MTPROTO_DIRECT_NETWORK_NOT_VALIDATED")
    }

    companion object {
        fun selectDefaultValidated(connectivity: ConnectivityManager): MtProtoPhysicalNetworkRoute {
            // activeNetwork is Android's selected default route when no VPN owns
            // the default. Do not accept it unless it is a validated physical link.
            val active = connectivity.activeNetwork
            val activeCaps = active?.let(connectivity::getNetworkCapabilities)
            if (active != null && activeCaps != null && isValidatedPhysical(activeCaps)) {
                return MtProtoPhysicalNetworkRoute(connectivity, active)
            }

            // With an active VPN, activeNetwork is the VPN itself and must never
            // be bound as a "physical" direct route. A single validated underlay
            // is still unambiguous; multiple underlays require explicit selection.
            @Suppress("DEPRECATION")
            val candidates = connectivity.allNetworks.filter { network ->
                val caps = connectivity.getNetworkCapabilities(network) ?: return@filter false
                isValidatedPhysical(caps)
            }
            if (candidates.isEmpty()) throw java.io.IOException("MTPROTO_DIRECT_NETWORK_UNAVAILABLE")
            if (candidates.size != 1) throw java.io.IOException("MTPROTO_DIRECT_NETWORK_AMBIGUOUS")
            return MtProtoPhysicalNetworkRoute(connectivity, candidates.single())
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
