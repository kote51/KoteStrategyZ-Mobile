package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AutoStrategyTestPolicyTest {
    private fun profile(id: String, service: ServiceId = ServiceId.YOUTUBE) =
        StrategyProfile(id, service, listOf("ciadpi", "-s1"), "test $id")

    private fun success(
        id: String,
        service: ServiceId = ServiceId.YOUTUBE,
        latencyMs: Long = 100,
        completedAtMs: Long = 1_000,
    ) = StrategyProbeEvidence(
        service = service,
        strategyProfileId = id,
        steps = StrategyProbeStage.values().map {
            StrategyProbeStep(it, StrategyProbeStatus.PASS, latencyMs)
        },
        completedAtMs = completedAtMs,
    )

    @Test fun requiresDnsTcpTlsAndHttpForEndToEndSuccess() {
        assertTrue(AutoStrategyTestPolicy.isEndToEndSuccess(success("a")))
        val partial = success("b").copy(steps = success("b").steps.dropLast(1))
        assertFalse(AutoStrategyTestPolicy.isEndToEndSuccess(partial))
    }

    @Test fun failedOrSkippedStageNeverCountsAsSuccess() {
        val failed = success("a").copy(steps = success("a").steps.map {
            if (it.stage == StrategyProbeStage.TLS) it.copy(status = StrategyProbeStatus.FAIL) else it
        })
        val skipped = success("b").copy(steps = success("b").steps.map {
            if (it.stage == StrategyProbeStage.HTTP) it.copy(status = StrategyProbeStatus.SKIPPED) else it
        })
        assertFalse(AutoStrategyTestPolicy.isEndToEndSuccess(failed))
        assertFalse(AutoStrategyTestPolicy.isEndToEndSuccess(skipped))
    }

    @Test fun lastKnownGoodIsRevalidatedFirstButNotAssumedHealthy() {
        val candidates = listOf(profile("a"), profile("b"))
        val order = AutoStrategyTestPolicy.probeOrder(
            candidates, ServiceId.YOUTUBE, emptyList(), nowMs = 10, lastKnownGoodProfileId = "b",
        )
        assertEquals(listOf("b", "a"), order.map { it.id })
    }

    @Test fun failedLastKnownGoodDoesNotJumpAheadOfUntestedCandidate() {
        val candidates = listOf(profile("old-good"), profile("untested"))
        val failed = success("old-good").copy(
            steps = success("old-good").steps.map {
                if (it.stage == StrategyProbeStage.HTTP) it.copy(status = StrategyProbeStatus.FAIL) else it
            },
        )
        val order = AutoStrategyTestPolicy.probeOrder(
            candidates, ServiceId.YOUTUBE, listOf(failed), nowMs = 2_000,
            lastKnownGoodProfileId = "old-good",
        )
        assertEquals(listOf("untested", "old-good"), order.map { it.id })
    }

    @Test fun untestedCandidatesPrecedePreviouslyFailedCandidates() {
        val candidates = listOf(profile("failed"), profile("new"))
        val failed = success("failed").copy(
            steps = success("failed").steps.map {
                if (it.stage == StrategyProbeStage.TCP) it.copy(status = StrategyProbeStatus.FAIL) else it
            },
            consecutiveFailures = 2,
        )
        val order = AutoStrategyTestPolicy.probeOrder(
            candidates, ServiceId.YOUTUBE, listOf(failed), nowMs = 10,
        )
        assertEquals(listOf("new", "failed"), order.map { it.id })
    }

    @Test fun activeCooldownExcludesCandidateUntilDeadline() {
        val candidates = listOf(profile("cooling"), profile("ready"))
        val cooling = success("cooling").copy(cooldownUntilMs = 500)
        val before = AutoStrategyTestPolicy.probeOrder(
            candidates, ServiceId.YOUTUBE, listOf(cooling), nowMs = 499,
        )
        val after = AutoStrategyTestPolicy.probeOrder(
            candidates, ServiceId.YOUTUBE, listOf(cooling), nowMs = 500,
        )
        assertEquals(listOf("ready"), before.map { it.id })
        assertEquals(listOf("ready", "cooling"), after.map { it.id })
    }

    @Test fun successfulCandidatesAreOrderedByCompleteProbeLatency() {
        val candidates = listOf(profile("slow"), profile("fast"))
        val order = AutoStrategyTestPolicy.probeOrder(
            candidates, ServiceId.YOUTUBE,
            listOf(success("slow", latencyMs = 90), success("fast", latencyMs = 20)),
            nowMs = 2_000,
        )
        assertEquals(listOf("fast", "slow"), order.map { it.id })
    }

    @Test fun missingLatencyNeverWinsAsZeroLatency() {
        val candidates = listOf(profile("incomplete"), profile("measured"))
        val incomplete = success("incomplete", latencyMs = 10).copy(
            steps = success("incomplete", latencyMs = 10).steps.mapIndexed { index, step ->
                if (index == 0) step.copy(latencyMs = null) else step
            },
        )
        val measured = success("measured", latencyMs = 500)
        val order = AutoStrategyTestPolicy.probeOrder(
            candidates, ServiceId.YOUTUBE, listOf(incomplete, measured), nowMs = 2_000,
        )
        assertEquals(listOf("measured", "incomplete"), order.map { it.id })
    }

    @Test fun candidatesFromOtherServicesAreNeverMixed() {
        val candidates = listOf(profile("yt"), profile("discord", ServiceId.DISCORD))
        val order = AutoStrategyTestPolicy.probeOrder(
            candidates, ServiceId.YOUTUBE, emptyList(), nowMs = 0,
        )
        assertEquals(listOf("yt"), order.map { it.id })
    }

    @Test fun duplicateCandidateIdsAreReturnedOnlyOnce() {
        val order = AutoStrategyTestPolicy.probeOrder(
            listOf(profile("same"), profile("same")), ServiceId.YOUTUBE, emptyList(), nowMs = 0,
        )
        assertEquals(listOf("same"), order.map { it.id })
    }
}
