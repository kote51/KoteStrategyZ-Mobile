package com.kotestrategyz.android

import android.net.Network
import com.kotestrategyz.core.IpFamily
import com.kotestrategyz.core.IpFamilyAutoController
import com.kotestrategyz.core.IpFamilyDecision
import com.kotestrategyz.core.IpFamilyMode
import com.kotestrategyz.core.IpFamilyProbe

data class NetworkFamilyAutoResult(
    val ipv4: List<NetworkHostDiagnostic>,
    val ipv6: List<NetworkHostDiagnostic>,
    val decision: IpFamilyDecision,
    /** Set by the service only after the native engine has actually been restarted. */
    val routeApplied: Boolean = false,
)

/**
 * Runs DNS, TCP and certificate-verified TLS probes bound to one physical
 * Android Network. A configurable quorum prevents one unrelated endpoint
 * (for example Telegram Bot API) from disabling an otherwise usable family.
 */
object NetworkFamilyAutoProbe {
    fun probeServices(
        network: Network,
        hosts: List<String>,
        controller: IpFamilyAutoController,
        mode: IpFamilyMode = IpFamilyMode.AUTO_FAILOVER,
        timeoutMillis: Int = 3500,
        minimumSuccessfulHosts: Int = ((hosts.size + 1) / 2).coerceAtLeast(1),
    ): NetworkFamilyAutoResult {
        require(hosts.isNotEmpty())
        require(minimumSuccessfulHosts in 1..hosts.size) {
            "minimumSuccessfulHosts must be between 1 and hosts.size"
        }
        val ipv4 = hosts.map { host ->
            NetworkDiagnostics.probe(network, host, AddressFamily.IPV4, timeoutMillis = timeoutMillis)
        }
        val ipv6 = hosts.map { host ->
            NetworkDiagnostics.probe(network, host, AddressFamily.IPV6, timeoutMillis = timeoutMillis)
        }
        fun averageLatency(results: List<NetworkHostDiagnostic>): Long? {
            val values = results.filter { it.tcp.success }.mapNotNull { it.tcp.elapsedMillis }
            return values.takeIf { it.isNotEmpty() }?.average()?.toLong()
        }
        val decision = controller.update(
            mode,
            // Decide family reachability at TCP; report TLS independently so one SNI/handshake timeout cannot mark the whole family unavailable.
            IpFamilyProbe(IpFamily.IPV4, ipv4.count { it.tcp.success } >= minimumSuccessfulHosts, averageLatency(ipv4)),
            IpFamilyProbe(IpFamily.IPV6, ipv6.count { it.tcp.success } >= minimumSuccessfulHosts, averageLatency(ipv6)),
        )
        return NetworkFamilyAutoResult(ipv4, ipv6, decision)
    }
}
