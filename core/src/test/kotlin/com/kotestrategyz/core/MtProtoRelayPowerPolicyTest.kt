package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MtProtoRelayPowerPolicyTest {
    @Test fun idleWatchdogUsesLongerSleepAndProbeIntervals() {
        assertEquals(5_000L, MtProtoRelayPowerPolicy.loopDelayMs(0))
        assertEquals(5_000L, MtProtoRelayPowerPolicy.routeModeCheckIntervalMs(0))
        assertEquals(15_000L, MtProtoRelayPowerPolicy.autoRouteCheckIntervalMs(0))
        assertEquals(120_000L, MtProtoRelayPowerPolicy.healthProbeIntervalMs(0))
    }

    @Test fun activeClientsKeepResponsiveRecoveryCadence() {
        assertEquals(2_000L, MtProtoRelayPowerPolicy.loopDelayMs(1))
        assertEquals(2_000L, MtProtoRelayPowerPolicy.routeModeCheckIntervalMs(1))
        assertEquals(5_000L, MtProtoRelayPowerPolicy.autoRouteCheckIntervalMs(1))
        assertEquals(30_000L, MtProtoRelayPowerPolicy.healthProbeIntervalMs(1))
        assertEquals(2_000L, MtProtoRelayPowerPolicy.loopDelayMs(8))
    }

    @Test fun idleIntervalsAreNeverMoreAggressiveThanActiveIntervals() {
        assertTrue(MtProtoRelayPowerPolicy.loopDelayMs(0) >= MtProtoRelayPowerPolicy.loopDelayMs(1))
        assertTrue(MtProtoRelayPowerPolicy.autoRouteCheckIntervalMs(0) >= MtProtoRelayPowerPolicy.autoRouteCheckIntervalMs(1))
        assertTrue(MtProtoRelayPowerPolicy.healthProbeIntervalMs(0) >= MtProtoRelayPowerPolicy.healthProbeIntervalMs(1))
    }

    @Test fun negativeClientCountsAreTreatedAsIdle() {
        assertEquals(
            MtProtoRelayPowerPolicy.IDLE_HEALTH_PROBE_INTERVAL_MS,
            MtProtoRelayPowerPolicy.healthProbeIntervalMs(-1),
        )
    }
}
