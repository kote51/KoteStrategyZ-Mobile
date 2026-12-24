package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ServiceTrafficHealthMonitorTest {
    private fun result(service: ServiceId, profile: String, passed: Boolean, latency: Long, at: Long) =
        ProbeResult(service, profile, passed, latency, at)

    @Test fun requiresEnoughSamplesBeforeDeclaringHealthy() {
        val monitor = ServiceTrafficHealthMonitor()
        repeat(3) { monitor.observe(result(ServiceId.YOUTUBE, "yt-a", true, 100, it.toLong())) }
        assertEquals(TrafficHealth.WARMING_UP, monitor.snapshot(ServiceId.YOUTUBE, "yt-a").health)
        assertEquals(TrafficHealth.HEALTHY, monitor.observe(result(ServiceId.YOUTUBE, "yt-a", true, 120, 4)).health)
    }

    @Test fun detectsFailureRatioAndTotalOutage() {
        val monitor = ServiceTrafficHealthMonitor()
        repeat(4) { i ->
            monitor.observe(result(ServiceId.DISCORD, "dc-a", i == 0, 100, i.toLong()))
        }
        assertEquals(TrafficHealth.DEGRADED, monitor.snapshot(ServiceId.DISCORD, "dc-a").health)

        val down = ServiceTrafficHealthMonitor()
        repeat(4) { i ->
            down.observe(result(ServiceId.TELEGRAM, "tg-a", false, 0, i.toLong()))
        }
        assertEquals(TrafficHealth.UNAVAILABLE, down.snapshot(ServiceId.TELEGRAM, "tg-a").health)
    }

    @Test fun detectsLatencyRegressionAgainstServiceProfileBaseline() {
        val monitor = ServiceTrafficHealthMonitor(
            TrafficHealthPolicy(maximumMedianLatencyMs = 10_000, latencyRegressionRatio = 2.0)
        )
        monitor.setBaseline(ServiceId.YOUTUBE, "yt-a", 100)
        repeat(4) { i ->
            monitor.observe(result(ServiceId.YOUTUBE, "yt-a", true, 250, i.toLong()))
        }
        val state = monitor.snapshot(ServiceId.YOUTUBE, "yt-a")
        assertEquals(TrafficHealth.DEGRADED, state.health)
        assertEquals(250L, state.medianLatencyMs)
    }

    @Test fun windowsAreIsolatedByServiceAndProfile() {
        val monitor = ServiceTrafficHealthMonitor()
        repeat(4) { i ->
            monitor.observe(result(ServiceId.YOUTUBE, "yt-a", false, 0, i.toLong()))
            monitor.observe(result(ServiceId.DISCORD, "dc-a", true, 80, i.toLong()))
        }
        assertEquals(TrafficHealth.UNAVAILABLE, monitor.snapshot(ServiceId.YOUTUBE, "yt-a").health)
        assertEquals(TrafficHealth.HEALTHY, monitor.snapshot(ServiceId.DISCORD, "dc-a").health)
        assertEquals(0, monitor.snapshot(ServiceId.YOUTUBE, "yt-b").samples)
        assertNull(monitor.snapshot(ServiceId.YOUTUBE, "yt-b").successRatio)
    }

    @Test fun rollingWindowForgetsOldFailures() {
        val monitor = ServiceTrafficHealthMonitor(TrafficHealthPolicy(windowSize = 4, minimumSamples = 4))
        repeat(4) { i -> monitor.observe(result(ServiceId.TELEGRAM, "tg-a", false, 0, i.toLong())) }
        assertEquals(TrafficHealth.UNAVAILABLE, monitor.snapshot(ServiceId.TELEGRAM, "tg-a").health)
        repeat(4) { i -> monitor.observe(result(ServiceId.TELEGRAM, "tg-a", true, 90, (i + 4).toLong())) }
        assertEquals(TrafficHealth.HEALTHY, monitor.snapshot(ServiceId.TELEGRAM, "tg-a").health)
    }
}
