package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TrafficHealthRollbackIntegrationTest {
    private class HealthyEngine(private val service: ServiceId) : PerServiceEngine {
        private var running = false
        override fun start(profile: StrategyProfile): Boolean {
            running = profile.service == service
            return running
        }
        override fun probe(service: ServiceId): Boolean = running && service == this.service
        override fun stop() { running = false }
    }

    @Test fun degradedLiveProfileAutomaticallyRollsBackOnlyItsService() {
        val profiles = listOf(
            StrategyProfile("yt-base", ServiceId.YOUTUBE, listOf("ciadpi", "--split=1")),
            StrategyProfile("yt-alt", ServiceId.YOUTUBE, listOf("ciadpi", "--split=2")),
            StrategyProfile("dc-base", ServiceId.DISCORD, listOf("ciadpi", "--split=1")),
        )
        val runtime = PerServiceStrategyRuntime(profiles, PerServiceEngineFactory { HealthyEngine(it) })
        assertTrue(runtime.start(ServiceId.YOUTUBE).applied)
        assertTrue(runtime.start(ServiceId.DISCORD).applied)
        assertTrue(runtime.applyCandidate(ServiceId.YOUTUBE, "yt-alt").applied)

        val monitor = ServiceTrafficHealthMonitor()
        var last = StrategyApplyResult(false, ServiceId.YOUTUBE, null, "NOT_RUN")
        repeat(5) { index ->
            val snapshot = monitor.observe(
                ProbeResult(ServiceId.YOUTUBE, "yt-alt", false, null, index.toLong())
            )
            last = runtime.recordTrafficHealth(snapshot)
        }

        assertEquals("ROLLED_BACK", last.reason)
        assertEquals("yt-base", runtime.snapshot(ServiceId.YOUTUBE).activeProfile?.id)
        assertTrue(runtime.snapshot(ServiceId.YOUTUBE).running)
        assertEquals("dc-base", runtime.snapshot(ServiceId.DISCORD).activeProfile?.id)
        assertTrue(runtime.snapshot(ServiceId.DISCORD).running)
    }

    @Test fun staleProbeCannotRollbackNewlySelectedProfile() {
        val profiles = listOf(
            StrategyProfile("yt-base", ServiceId.YOUTUBE, listOf("ciadpi", "--split=1")),
            StrategyProfile("yt-alt", ServiceId.YOUTUBE, listOf("ciadpi", "--split=2")),
        )
        val runtime = PerServiceStrategyRuntime(profiles, PerServiceEngineFactory { HealthyEngine(it) })
        runtime.start(ServiceId.YOUTUBE)
        runtime.applyCandidate(ServiceId.YOUTUBE, "yt-alt")
        val stale = TrafficHealthSnapshot(
            ServiceId.YOUTUBE, "yt-base", TrafficHealth.UNAVAILABLE,
            8, 0, 0.0, null, null,
        )
        assertEquals("STALE_PROFILE_HEALTH", runtime.recordTrafficHealth(stale).reason)
        assertEquals("yt-alt", runtime.snapshot(ServiceId.YOUTUBE).activeProfile?.id)
    }
}
