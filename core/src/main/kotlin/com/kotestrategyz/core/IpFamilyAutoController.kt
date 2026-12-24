package com.kotestrategyz.core

/**
 * Stateful IPv4/IPv6 selector with failure hysteresis and anti-flap recovery.
 *
 * It makes a route decision only from end-to-end probe results. It does not
 * itself bind sockets or alter Android VPN routing; the platform adapter must
 * apply the returned family to the actual transport before advertising a switch.
 */
class IpFamilyAutoController(
    private val failuresBeforeFailover: Int = 2,
    private val preferredRecoverySamples: Int = 3,
    private val minimumLatencyImprovementPercent: Int = 20,
) {
    private var current: IpFamily? = null
    private var currentFailures = 0
    private var preferredWins = 0

    init {
        require(failuresBeforeFailover > 0)
        require(preferredRecoverySamples > 0)
        require(minimumLatencyImprovementPercent in 0..100)
    }

    @Synchronized
    fun currentFamily(): IpFamily? = current

    @Synchronized
    fun update(
        mode: IpFamilyMode,
        ipv4: IpFamilyProbe,
        ipv6: IpFamilyProbe,
    ): IpFamilyDecision {
        require(ipv4.family == IpFamily.IPV4)
        require(ipv6.family == IpFamily.IPV6)
        val before = current
        val probes = mapOf(IpFamily.IPV4 to ipv4, IpFamily.IPV6 to ipv6)

        val decision = when (mode) {
            IpFamilyMode.IPV4_ONLY -> fixed(IpFamily.IPV4, ipv4)
            IpFamilyMode.IPV6_ONLY -> fixed(IpFamily.IPV6, ipv6)
            IpFamilyMode.AUTO -> autoLatency(probes)
            IpFamilyMode.AUTO_FAILOVER -> failover(probes)
        }
        current = decision.selected
        return decision.copy(changed = decision.selected != null && decision.selected != before)
    }

    private fun fixed(family: IpFamily, probe: IpFamilyProbe): IpFamilyDecision {
        currentFailures = 0
        preferredWins = 0
        return IpFamilyDecision(
            selected = family.takeIf { probe.reachable },
            changed = false,
            reason = if (probe.reachable) "FORCED_BY_USER" else "FORCED_FAMILY_UNREACHABLE",
        )
    }

    private fun autoLatency(probes: Map<IpFamily, IpFamilyProbe>): IpFamilyDecision {
        val reachable = probes.values.filter { it.reachable }
        if (reachable.isEmpty()) {
            currentFailures = 0
            preferredWins = 0
            return IpFamilyDecision(null, false, "NO_FAMILY_REACHABLE")
        }
        val best = reachable.minBy { it.latencyMs ?: Long.MAX_VALUE }
        val active = current?.let(probes::get)
        currentFailures = 0

        // AUTO may fail over immediately when the active family is unreachable.
        if (active?.reachable != true) {
            preferredWins = 0
            return IpFamilyDecision(best.family, false,
                if (current == null) "LOWEST_MEASURED_LATENCY" else "CURRENT_UNREACHABLE_FALLBACK")
        }
        if (best.family == current) {
            preferredWins = 0
            return IpFamilyDecision(current, false, "CURRENT_FAMILY_LOWEST_LATENCY")
        }

        val currentLatency = active.latencyMs
        val bestLatency = best.latencyMs
        val clearlyBetter = currentLatency != null && bestLatency != null &&
            bestLatency * 100L < currentLatency * (100 - minimumLatencyImprovementPercent)
        if (!clearlyBetter) {
            preferredWins = 0
            return IpFamilyDecision(current, false, "CURRENT_FAMILY_WITHIN_LATENCY_MARGIN")
        }

        preferredWins++
        if (preferredWins < preferredRecoverySamples) {
            return IpFamilyDecision(current, false, "WAITING_FOR_PREFERRED_LATENCY_CONFIRMATION")
        }
        preferredWins = 0
        return IpFamilyDecision(best.family, false, "PREFERRED_LATENCY_CONFIRMED")
    }

    private fun failover(probes: Map<IpFamily, IpFamilyProbe>): IpFamilyDecision {
        val active = current?.let(probes::get)
        if (current == null) {
            val initial = probes.values.filter { it.reachable }
                .minByOrNull { it.latencyMs ?: Long.MAX_VALUE }
                ?: return IpFamilyDecision(null, false, "NO_FAMILY_REACHABLE")
            currentFailures = 0
            return IpFamilyDecision(initial.family, false, "INITIAL_REACHABLE_FAMILY")
        }

        if (active?.reachable != true) {
            currentFailures++
            preferredWins = 0
            if (currentFailures < failuresBeforeFailover) {
                return IpFamilyDecision(current, false, "WAITING_FOR_FAILOVER_CONFIRMATION")
            }
            val fallback = probes.values.firstOrNull { it.family != current && it.reachable }
            if (fallback == null) {
                return IpFamilyDecision(null, false, "CURRENT_FAILED_NO_FALLBACK")
            }
            currentFailures = 0
            return IpFamilyDecision(fallback.family, false, "FAILOVER_AFTER_CONFIRMED_FAILURE")
        }

        currentFailures = 0
        val alternative = probes.values.firstOrNull { it.family != current }
        if (alternative?.reachable == true) {
            val activeLatency = active.latencyMs
            val alternativeLatency = alternative.latencyMs
            val clearlyBetter = activeLatency != null && alternativeLatency != null &&
                alternativeLatency * 100L < activeLatency * (100 - minimumLatencyImprovementPercent)
            preferredWins = if (clearlyBetter) preferredWins + 1 else 0
            if (preferredWins >= preferredRecoverySamples) {
                preferredWins = 0
                return IpFamilyDecision(alternative.family, false, "PREFERRED_FAMILY_RECOVERED")
            }
        } else {
            preferredWins = 0
        }
        return IpFamilyDecision(current, false, "KEEP_CURRENT_FAMILY")
    }
}
