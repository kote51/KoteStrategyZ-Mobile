package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CandidateProbeBindingTest {
    @Test fun candidateMustBeProbedForItsOwnServiceAndProfile() {
        val profiles = listOf(
            StrategyProfile("yt-base", ServiceId.YOUTUBE, listOf("ciadpi")),
            StrategyProfile("yt-candidate", ServiceId.YOUTUBE, listOf("ciadpi", "--split=2")),
        )
        val runtime = PerServiceStrategyRuntime(profiles, PerServiceEngineFactory { service ->
            object : PerServiceEngine {
                override fun start(profile: StrategyProfile) = true
                override fun probe(service: ServiceId) = true
                override fun probeResult(service: ServiceId, profile: StrategyProfile) =
                    ProbeResult(ServiceId.DISCORD, "some-other-profile", true, 5, 1, "MISBOUND")
                override fun stop() = Unit
            }
        })
        assertTrue(runtime.start(ServiceId.YOUTUBE).applied)
        val result = runtime.applyCandidate(ServiceId.YOUTUBE, "yt-candidate")
        assertFalse(result.applied)
        assertEquals("CANDIDATE_PROBE_FAILED", result.reason)
        assertEquals("yt-base", runtime.snapshot(ServiceId.YOUTUBE).activeProfile?.id)
    }

    @Test fun candidateCanUseRealServiceSpecificProbeResultOverride() {
        val profiles = listOf(
            StrategyProfile("tg-base", ServiceId.TELEGRAM, listOf("ciadpi")),
            StrategyProfile("tg-candidate", ServiceId.TELEGRAM, listOf("ciadpi", "--split=2")),
        )
        val runtime = PerServiceStrategyRuntime(profiles, PerServiceEngineFactory { service ->
            object : PerServiceEngine {
                override fun start(profile: StrategyProfile) = true
                override fun probe(service: ServiceId) = true
                override fun probeResult(service: ServiceId, profile: StrategyProfile) =
                    ProbeResult(service, profile.id, true, 45, 10, "SERVICE_ENDPOINT_OK")
                override fun stop() = Unit
            }
        })
        runtime.start(ServiceId.TELEGRAM)
        val result = runtime.applyCandidate(ServiceId.TELEGRAM, "tg-candidate")
        assertTrue(result.applied)
        assertEquals("tg-candidate", runtime.snapshot(ServiceId.TELEGRAM).activeProfile?.id)
    }
}
