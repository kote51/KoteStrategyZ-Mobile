package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals

class ServiceHealthPolicyTest {
    private val policy = ServiceHealthPolicy(failuresToDegrade = 2, successesToRecover = 2)

    private fun probe(service: ServiceId, passed: Boolean, at: Long, latencyMs: Long? = if (passed) 42 else null) =
        ProbeResult(service, "default", passed, latencyMs, at)

    @Test
    fun `requires consecutive failures before degrading service`() {
        val first = policy.apply(ServiceHealthState(ServiceId.TELEGRAM), probe(ServiceId.TELEGRAM, false, 1))
        assertEquals(ServiceHealth.UNKNOWN, first.state.health)
        assertEquals(HealthTransition.NO_CHANGE, first.transition)

        val second = policy.apply(first.state, probe(ServiceId.TELEGRAM, false, 2))
        assertEquals(ServiceHealth.DEGRADED, second.state.health)
        assertEquals(HealthTransition.BECAME_DEGRADED, second.transition)
    }

    @Test
    fun `requires consecutive successes before recovery`() {
        val degraded = ServiceHealthState(
            ServiceId.DISCORD, ServiceHealth.DEGRADED, consecutiveFailures = 2,
            lastCheckedAtEpochMs = 2,
        )
        val first = policy.apply(degraded, probe(ServiceId.DISCORD, true, 3))
        assertEquals(ServiceHealth.DEGRADED, first.state.health)
        val second = policy.apply(first.state, probe(ServiceId.DISCORD, true, 4))
        assertEquals(ServiceHealth.HEALTHY, second.state.health)
        assertEquals(HealthTransition.BECAME_HEALTHY, second.transition)
    }

    @Test
    fun `stale probe result is ignored`() {
        val current = ServiceHealthState(
            ServiceId.YOUTUBE, ServiceHealth.HEALTHY, lastCheckedAtEpochMs = 10,
        )
        val decision = policy.apply(current, probe(ServiceId.YOUTUBE, false, 9))
        assertEquals(current, decision.state)
        assertEquals(HealthTransition.IGNORED_STALE_RESULT, decision.transition)
    }

    @Test
    fun `services are tracked independently`() {
        val telegram = policy.apply(
            ServiceHealthState(ServiceId.TELEGRAM),
            probe(ServiceId.TELEGRAM, false, 1),
        ).state
        val youtube = ServiceHealthState(ServiceId.YOUTUBE, ServiceHealth.HEALTHY)
        assertEquals(ServiceHealth.UNKNOWN, telegram.health)
        assertEquals(ServiceHealth.HEALTHY, youtube.health)
    }

    @Test
    fun `sustained latency regression degrades and then recovers service`() {
        val latencyPolicy = ServiceHealthPolicy(
            failuresToDegrade = 2,
            successesToRecover = 2,
            maxLatencyMs = 5000,
            latencyRegressionRatio = 2.0,
        )
        var state = ServiceHealthState(ServiceId.YOUTUBE)
        state = latencyPolicy.apply(state, probe(ServiceId.YOUTUBE, true, 1, 1000)).state
        assertEquals(1000L, state.baselineLatencyMs)

        state = latencyPolicy.apply(state, probe(ServiceId.YOUTUBE, true, 2, 2501)).state
        assertEquals(1, state.consecutiveFailures)
        state = latencyPolicy.apply(state, probe(ServiceId.YOUTUBE, true, 3, 2501)).state
        assertEquals(ServiceHealth.DEGRADED, state.health)
        assertEquals("LATENCY_DEGRADED:", state.lastDetail)

        state = latencyPolicy.apply(state, probe(ServiceId.YOUTUBE, true, 4, 1000)).state
        state = latencyPolicy.apply(state, probe(ServiceId.YOUTUBE, true, 5, 1000)).state
        assertEquals(ServiceHealth.HEALTHY, state.health)
    }
}
