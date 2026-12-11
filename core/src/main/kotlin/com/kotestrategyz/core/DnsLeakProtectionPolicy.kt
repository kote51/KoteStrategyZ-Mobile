package com.kotestrategyz.core

enum class DnsTunnelState { DOWN, STARTING, UP, STOPPING, UNKNOWN }
enum class DnsRouteEvidence { VERIFIED_AWG, VERIFIED_PHYSICAL, UNKNOWN }
enum class DnsLeakMode { FAIL_CLOSED, FAIL_OPEN }
enum class DnsPacketAction { FORWARD_THROUGH_AWG, BLOCK, ALLOW_DEGRADED }

data class DnsRouteDecision(
    val action: DnsPacketAction,
    val reason: String,
    val degraded: Boolean,
)

/**
 * Pure policy gate for DNS forwarding. This is not a packet interceptor.
 * The AWG TUN adapter must obtain route evidence and enforce the returned
 * action before this policy can be considered active leak protection.
 */
object DnsLeakProtectionPolicy {
    fun decide(
        mode: DnsLeakMode,
        tunnel: DnsTunnelState,
        routeEvidence: DnsRouteEvidence,
    ): DnsRouteDecision {
        if (tunnel == DnsTunnelState.UP && routeEvidence == DnsRouteEvidence.VERIFIED_AWG) {
            return DnsRouteDecision(DnsPacketAction.FORWARD_THROUGH_AWG, "AWG_ROUTE_VERIFIED", false)
        }

        val reason = when {
            tunnel != DnsTunnelState.UP -> "AWG_NOT_READY"
            routeEvidence == DnsRouteEvidence.VERIFIED_PHYSICAL -> "DNS_ROUTE_BYPASSES_AWG"
            else -> "DNS_ROUTE_UNVERIFIED"
        }
        return when (mode) {
            DnsLeakMode.FAIL_CLOSED ->
                DnsRouteDecision(DnsPacketAction.BLOCK, reason, true)
            DnsLeakMode.FAIL_OPEN ->
                DnsRouteDecision(DnsPacketAction.ALLOW_DEGRADED, "${reason}_FAIL_OPEN", true)
        }
    }
}
