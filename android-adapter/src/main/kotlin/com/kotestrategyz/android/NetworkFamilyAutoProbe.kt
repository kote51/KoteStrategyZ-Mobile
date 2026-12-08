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
 * Probes every required service endpoint over both families. A family is
 * considered healthy only when all configured endpoints pass DNS, TCP and
 * certificate-verified TLS. The caller applies a changed decision to the native
 * engine; this class never reports a route change by itself.
 */
object NetworkFamilyAutoProbe {
    fun probeServices(
        network: Network,
        hosts: List<String>,
        controller: IpFamilyAutoController,
        mode: IpFamilyMode = IpFamilyMode.AUTO_FAILOVER,
        timeoutMillis: Int = 3500,
    ): NetworkFamilyAutoResult {
        require(hosts.isNotEmpty())
        val ipv4 = hosts.map { host ->
            NetworkDiagnostics.probe(network, host, AddressFamily.IPV4, timeoutMillis = timeoutMillis)
        }
        val ipv6 = hosts.map { host ->
            NetworkDiagnostics.probe(network, host, AddressFamily.IPV6, timeoutMillis = timeoutMillis)
        }
        fun averageLatency(results: List<NetworkHostDiagnostic>): Long? {
            val values = results.mapNotNull { it.tls.elapsedMillis }
            return values.takeIf { it.isNotEmpty() }?.average()?.toLong()
        }
        val decision = controller.update(
            mode,
            IpFamilyProbe(IpFamily.IPV4, ipv4.all { it.success }, averageLatency(ipv4)),
            IpFamilyProbe(IpFamily.IPV6, ipv6.all { it.success }, averageLatency(ipv6)),
        )
        return NetworkFamilyAutoResult(ipv4, ipv6, decision)
    }
}
