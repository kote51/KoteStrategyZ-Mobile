package com.kotestrategyz.core

/** User-selected IP family policy for the upstream network path. */
enum class IpFamilyMode {
    /** Select the reachable family with the lowest measured latency. */
    AUTO,
    /** Prefer the current family and switch only when it fails; recover when it returns. */
    AUTO_FAILOVER,
    /** Never fall back to IPv6. */
    IPV4_ONLY,
    /** Never fall back to IPv4. */
    IPV6_ONLY,
}

enum class IpFamily { IPV4, IPV6 }

data class IpFamilyProbe(
    val family: IpFamily,
    val reachable: Boolean,
    val latencyMs: Long? = null,
) {
    init {
        require(latencyMs == null || latencyMs >= 0)
    }
}

data class IpFamilyDecision(
    val selected: IpFamily?,
    val changed: Boolean,
    val reason: String,
)

/**
 * Pure policy selector. Probes must test real end-to-end connectivity through the
 * selected family, not merely the presence of an interface address.
 */
object IpFamilySelector {
    fun select(
        mode: IpFamilyMode,
        ipv4: IpFamilyProbe,
        ipv6: IpFamilyProbe,
        current: IpFamily? = null,
    ): IpFamilyDecision {
        require(ipv4.family == IpFamily.IPV4)
        require(ipv6.family == IpFamily.IPV6)

        val available = listOf(ipv4, ipv6).filter { it.reachable }
        val selected = when (mode) {
            IpFamilyMode.IPV4_ONLY -> if (ipv4.reachable) IpFamily.IPV4 else null
            IpFamilyMode.IPV6_ONLY -> if (ipv6.reachable) IpFamily.IPV6 else null
            IpFamilyMode.AUTO -> available.minWithOrNull(
                compareBy<IpFamilyProbe> { it.latencyMs ?: Long.MAX_VALUE }
                    .thenBy { if (it.family == IpFamily.IPV4) 0 else 1 }
            )?.family
            IpFamilyMode.AUTO_FAILOVER -> {
                when {
                    current == IpFamily.IPV4 && ipv4.reachable -> IpFamily.IPV4
                    current == IpFamily.IPV6 && ipv6.reachable -> IpFamily.IPV6
                    current == IpFamily.IPV4 && ipv6.reachable -> IpFamily.IPV6
                    current == IpFamily.IPV6 && ipv4.reachable -> IpFamily.IPV4
                    ipv4.reachable -> IpFamily.IPV4
                    ipv6.reachable -> IpFamily.IPV6
                    else -> null
                }
            }
        }

        val reason = when {
            selected == null -> "No end-to-end reachable IP family"
            selected == current -> "Current IP family is healthy"
            mode == IpFamilyMode.IPV4_ONLY || mode == IpFamilyMode.IPV6_ONLY -> "Forced by user"
            mode == IpFamilyMode.AUTO -> "Selected by reachability and latency"
            else -> "Automatic failover to the available family"
        }
        return IpFamilyDecision(selected, selected != null && selected != current, reason)
    }
}
