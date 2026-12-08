package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PerServiceStrategyRuntimeTest {
    private class FakeEngine(
        private val service: ServiceId,
        private val probeResult: () -> Boolean,
        private val closed: () -> Unit,
    ) : PerServiceEngine {
        var running = false
        override fun start(profile: StrategyProfile): Boolean {
            if (profile.service != service) return false
            running = true
            return true
        }
        override fun probe(service: ServiceId): Boolean = running && service == this.service && probeResult()
        override fun stop() { running = false; closed() }
    }

    private fun profiles() = ServiceId.values().flatMap { service ->
        listOf(
            StrategyProfile("base-${service.name.lowercase()}", service, listOf("ciadpi", "--split=1")),
            StrategyProfile("alt-${service.name.lowercase()}", service, listOf("ciadpi", "--split=2")),
        )
    }

    @Test fun candidatePromotionTouchesOnlyItsOwnService() {
        val created = mutableListOf<ServiceId>()
        val runtime = PerServiceStrategyRuntime(profiles(), PerServiceEngineFactory { service ->
            created += service
            FakeEngine(service, { true }, {})
        })
        ServiceId.values().forEach { assertTrue(runtime.start(it).applied) }
        val discordBefore = runtime.snapshot(ServiceId.DISCORD).activeProfile
        val telegramBefore = runtime.snapshot(ServiceId.TELEGRAM).activeProfile
        val instagramBefore = runtime.snapshot(ServiceId.INSTAGRAM).activeProfile

        val result = runtime.applyCandidate(ServiceId.YOUTUBE, "alt-youtube")

        assertTrue(result.applied)
        assertEquals("alt-youtube", runtime.snapshot(ServiceId.YOUTUBE).activeProfile?.id)
        assertEquals(discordBefore, runtime.snapshot(ServiceId.DISCORD).activeProfile)
        assertEquals(telegramBefore, runtime.snapshot(ServiceId.TELEGRAM).activeProfile)
        assertEquals(instagramBefore, runtime.snapshot(ServiceId.INSTAGRAM).activeProfile)
        assertTrue(runtime.snapshot(ServiceId.INSTAGRAM).running)
        assertEquals(2, created.count { it == ServiceId.YOUTUBE })
    }

    @Test fun failedCandidateLeavesLiveEngineAndOtherServicesUntouched() {
        val calls = mutableMapOf<ServiceId, Int>()
        val runtime = PerServiceStrategyRuntime(profiles(), PerServiceEngineFactory { service ->
            FakeEngine(service, {
                val n = (calls[service] ?: 0) + 1
                calls[service] = n
                false
            }, {})
        })
        runtime.start(ServiceId.YOUTUBE)
        runtime.start(ServiceId.DISCORD)
        val before = runtime.snapshot(ServiceId.YOUTUBE).activeProfile

        val result = runtime.applyCandidate(ServiceId.YOUTUBE, "alt-youtube")

        assertFalse(result.applied)
        assertEquals(before, runtime.snapshot(ServiceId.YOUTUBE).activeProfile)
        assertTrue(runtime.snapshot(ServiceId.YOUTUBE).running)
        assertTrue(runtime.snapshot(ServiceId.DISCORD).running)
    }

    @Test fun liveFailureRollsBackOnlyTheAffectedService() {
        var candidateEngineCreated = false
        val runtime = PerServiceStrategyRuntime(profiles(), PerServiceEngineFactory { service ->
            FakeEngine(service, { true }, {})
        })
        runtime.start(ServiceId.YOUTUBE)
        runtime.start(ServiceId.DISCORD)
        runtime.applyCandidate(ServiceId.YOUTUBE, "alt-youtube")
        val discord = runtime.snapshot(ServiceId.DISCORD).activeProfile

        val first = runtime.recordLiveProbe(ServiceId.YOUTUBE, false)
        val second = runtime.recordLiveProbe(ServiceId.YOUTUBE, false)

        assertEquals("WAITING_FOR_FAILURE_CONFIRMATION", first.reason)
        assertEquals("ROLLED_BACK", second.reason)
        assertEquals("base-youtube", runtime.snapshot(ServiceId.YOUTUBE).activeProfile?.id)
        assertEquals(discord, runtime.snapshot(ServiceId.DISCORD).activeProfile)
        assertTrue(runtime.snapshot(ServiceId.DISCORD).running)
    }
}
