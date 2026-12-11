package com.kotestrategyz.core

/**
 * Portable decision policy for service-aware routing.
 *
 * This policy does not intercept packets or publish routes to the TUN data
 * plane. The Android runtime must apply the returned decision only after the
 * corresponding engine is ready and verified.
 */
enum class ServiceRouteTarget {
    SHARED_ENGINE,
    DEDICATED_ENGINE,
    BLOCK,
}

data class ServiceRouteRule(
    val service: ServiceId,
    val target: ServiceRouteTarget,
    val priority: Int = 0,
    val enabled: Boolean = true,
)

data class ServiceRouteDecision(
    val service: ServiceId,
    val target: ServiceRouteTarget,
    val reason: String,
)

/**
 * Precedence: explicit user override > highest-priority enabled service rule >
 * configured default. Conflicting rules at the same priority fail closed.
 *
 * Missing engine availability never causes a direct/physical-network bypass.
 */
class ServiceRoutingPolicy(
    rules: List<ServiceRouteRule>,
    private val defaultTarget: ServiceRouteTarget = ServiceRouteTarget.SHARED_ENGINE,
    private val failClosed: Boolean = true,
) {
    private val rules = rules.toList()

    fun decide(
        service: ServiceId,
        availableTargets: Set<ServiceRouteTarget>,
        manualOverride: ServiceRouteTarget? = null,
    ): ServiceRouteDecision {
        val requested: ServiceRouteTarget
        val reason: String

        if (manualOverride != null) {
            requested = manualOverride
            reason = "USER_OVERRIDE"
        } else {
            val matching = rules.filter { it.enabled && it.service == service }
            if (matching.isEmpty()) {
                requested = defaultTarget
                reason = "DEFAULT_ROUTE"
            } else {
                val highestPriority = matching.maxOf { it.priority }
                val winners = matching.filter { it.priority == highestPriority }
                    .map { it.target }
                    .distinct()
                if (winners.size != 1) {
                    return ServiceRouteDecision(service, ServiceRouteTarget.BLOCK, "RULE_CONFLICT_FAIL_CLOSED")
                }
                requested = winners.single()
                reason = "SERVICE_RULE"
            }
        }

        if (requested == ServiceRouteTarget.BLOCK) {
            return ServiceRouteDecision(service, requested, reason)
        }
        if (requested in availableTargets) {
            return ServiceRouteDecision(service, requested, reason)
        }

        if (!failClosed && ServiceRouteTarget.SHARED_ENGINE in availableTargets) {
            return ServiceRouteDecision(service, ServiceRouteTarget.SHARED_ENGINE, "SAFE_SHARED_FALLBACK")
        }
        return ServiceRouteDecision(service, ServiceRouteTarget.BLOCK, "TARGET_UNAVAILABLE_FAIL_CLOSED")
    }
}
