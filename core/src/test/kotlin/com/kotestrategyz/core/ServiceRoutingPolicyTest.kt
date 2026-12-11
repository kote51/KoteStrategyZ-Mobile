package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals

class ServiceRoutingPolicyTest {
    @Test
    fun manualOverrideHasHighestPrecedence() {
        val policy = ServiceRoutingPolicy(
            rules = listOf(ServiceRouteRule(ServiceId.TELEGRAM, ServiceRouteTarget.DEDICATED_ENGINE, 10)),
        )
        val result = policy.decide(
            ServiceId.TELEGRAM,
            setOf(ServiceRouteTarget.SHARED_ENGINE, ServiceRouteTarget.DEDICATED_ENGINE),
            manualOverride = ServiceRouteTarget.SHARED_ENGINE,
        )
        assertEquals(ServiceRouteTarget.SHARED_ENGINE, result.target)
        assertEquals("USER_OVERRIDE", result.reason)
    }

    @Test
    fun highestPriorityServiceRuleWins() {
        val policy = ServiceRoutingPolicy(
            rules = listOf(
                ServiceRouteRule(ServiceId.DISCORD, ServiceRouteTarget.SHARED_ENGINE, 1),
                ServiceRouteRule(ServiceId.DISCORD, ServiceRouteTarget.DEDICATED_ENGINE, 5),
            ),
        )
        val result = policy.decide(
            ServiceId.DISCORD,
            setOf(ServiceRouteTarget.SHARED_ENGINE, ServiceRouteTarget.DEDICATED_ENGINE),
        )
        assertEquals(ServiceRouteTarget.DEDICATED_ENGINE, result.target)
        assertEquals("SERVICE_RULE", result.reason)
    }

    @Test
    fun conflictingRulesAtSamePriorityFailClosed() {
        val policy = ServiceRoutingPolicy(
            rules = listOf(
                ServiceRouteRule(ServiceId.YOUTUBE, ServiceRouteTarget.SHARED_ENGINE, 7),
                ServiceRouteRule(ServiceId.YOUTUBE, ServiceRouteTarget.DEDICATED_ENGINE, 7),
            ),
        )
        val result = policy.decide(
            ServiceId.YOUTUBE,
            setOf(ServiceRouteTarget.SHARED_ENGINE, ServiceRouteTarget.DEDICATED_ENGINE),
        )
        assertEquals(ServiceRouteTarget.BLOCK, result.target)
        assertEquals("RULE_CONFLICT_FAIL_CLOSED", result.reason)
    }

    @Test
    fun unavailableTargetNeverFallsBackToPhysicalNetwork() {
        val policy = ServiceRoutingPolicy(
            rules = listOf(ServiceRouteRule(ServiceId.TELEGRAM, ServiceRouteTarget.DEDICATED_ENGINE)),
        )
        val result = policy.decide(ServiceId.TELEGRAM, emptySet())
        assertEquals(ServiceRouteTarget.BLOCK, result.target)
        assertEquals("TARGET_UNAVAILABLE_FAIL_CLOSED", result.reason)
    }

    @Test
    fun optionalFallbackUsesOnlyVerifiedSharedEngine() {
        val policy = ServiceRoutingPolicy(
            rules = listOf(ServiceRouteRule(ServiceId.TELEGRAM, ServiceRouteTarget.DEDICATED_ENGINE)),
            failClosed = false,
        )
        val result = policy.decide(ServiceId.TELEGRAM, setOf(ServiceRouteTarget.SHARED_ENGINE))
        assertEquals(ServiceRouteTarget.SHARED_ENGINE, result.target)
        assertEquals("SAFE_SHARED_FALLBACK", result.reason)
    }
}
