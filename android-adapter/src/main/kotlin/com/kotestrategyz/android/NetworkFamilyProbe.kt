package com.kotestrategyz.android

import android.net.Network
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import android.os.SystemClock

enum class AddressFamily { IPV4, IPV6 }

data class TcpProbeResult(
    val host: String,
    val family: AddressFamily,
    val success: Boolean,
    val elapsedMillis: Long?,
    val resolvedAddressCount: Int,
    val error: String?
)

/**
 * Performs a network-bound DNS + TCP connect probe for one address family.
 * A successful TCP connect is not proof that TLS, HTTP, or a full app service works.
 */
object NetworkFamilyProbe {
    fun probe(
        network: Network,
        host: String,
        port: Int = 443,
        family: AddressFamily,
        timeoutMillis: Int = 3500
    ): TcpProbeResult {
        require(host.isNotBlank()) { "host must not be blank" }
        require(port in 1..65535) { "port out of range" }
        require(timeoutMillis > 0) { "timeout must be positive" }

        val addresses = try {
            network.getAllByName(host).filter { address ->
                when (family) {
                    AddressFamily.IPV4 -> address is Inet4Address
                    AddressFamily.IPV6 -> address is Inet6Address && !address.isLinkLocalAddress
                }
            }
        } catch (error: Exception) {
            return TcpProbeResult(host, family, false, null, 0, error.javaClass.simpleName)
        }

        if (addresses.isEmpty()) {
            return TcpProbeResult(host, family, false, null, 0, "NO_ADDRESS_FOR_FAMILY")
        }

        var lastError: String? = null
        for (address: InetAddress in addresses) {
            val socket = network.socketFactory.createSocket()
            val started = SystemClock.elapsedRealtime()
            try {
                socket.connect(InetSocketAddress(address, port), timeoutMillis)
                return TcpProbeResult(
                    host, family, true,
                    SystemClock.elapsedRealtime() - started,
                    addresses.size, null
                )
            } catch (error: Exception) {
                lastError = error.javaClass.simpleName
            } finally {
                try { socket.close() } catch (_: Exception) { }
            }
        }
        return TcpProbeResult(host, family, false, null, addresses.size, lastError ?: "CONNECT_FAILED")
    }
}
