package com.kotestrategyz.android

import android.net.Network
import com.kotestrategyz.core.IpFamily
import com.kotestrategyz.core.IpFamilyAutoController
import com.kotestrategyz.core.IpFamilyDecision
import com.kotestrategyz.core.IpFamilyMode
import com.kotestrategyz.core.IpFamilyProbe

data class NetworkFamilyAutoResult(
    val ipv4: NetworkHostDiagnostic,
    val ipv6: NetworkHostDiagnostic,
    val decision: IpFamilyDecision,
    /** False until the native transport can bind its own sockets to this family. */
    val routeApplied: Boolean = false,
)

/**
 * Runs paired IPv4/IPv6 DNS+TCP+TLS probes and feeds their end-to-end outcomes
 * into the anti-flap policy. This is a recommendation/diagnostic layer only:
 * it never claims that the native ByeDPI socket route has been changed.
 */
object NetworkFamilyAutoProbe {
    fun probe(
        network: Network,
        host: String,
        controller: IpFamilyAutoController,
        mode: IpFamilyMode = IpFamilyMode.AUTO_FAILOVER,
        timeoutMillis: Int = 3500,
    ): NetworkFamilyAutoResult {
        val ipv4 = NetworkDiagnostics.probe(
            network, host, AddressFamily.IPV4, timeoutMillis = timeoutMillis
        )
        val ipv6 = NetworkDiagnostics.probe(
            network, host, AddressFamily.IPV6, timeoutMillis = timeoutMillis
        )
        val decision = controller.update(
            mode,
            IpFamilyProbe(
                IpFamily.IPV4,
                ipv4.success,
                ipv4.tls.elapsedMillis,
            ),
            IpFamilyProbe(
                IpFamily.IPV6,
                ipv6.success,
                ipv6.tls.elapsedMillis,
            ),
        )
        return NetworkFamilyAutoResult(ipv4, ipv6, decision)
    }
}
