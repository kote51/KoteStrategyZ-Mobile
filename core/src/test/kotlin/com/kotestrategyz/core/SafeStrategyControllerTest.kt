package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SafeStrategyControllerTest {
    private fun profile(id: String, service: ServiceId) =
        StrategyProfile(id, service, listOf("ciadpi", "-q", id))

    private fun successfulEvidence(
        service: ServiceId,
        profileId: String,
        completedAtMs: Long,
        latencyMs: Long = 10,
    ) = StrategyProbeEvidence(
        service = service,
        strategyProfileId = profileId,
        steps = StrategyProbeStage.values().map {
            StrategyProbeStep(it, StrategyProbeStatus.PASS, latencyMs)
        },
        completedAtMs = completedAtMs,
    )

    @Test
    fun automaticTrialUsesUntestedCandidatesBeforePreviouslySuccessfulOnes() {
        val controller = SafeStrategyController(
            listOf(
                profile("yt-safe", ServiceId.YOUTUBE),
                profile("yt-known-fast", ServiceId.YOUTUBE),
                profile("yt-untested", ServiceId.YOUTUBE),
            )
        )
        val decision = controller.beginTrial(
            ServiceId.YOUTUBE,
            ServiceHealth.DEGRADED,
            emptySet(),
            20_000,
            probeEvidence = listOf(
                successfulEvidence(ServiceId.YOUTUBE, "yt-known-fast", 10_000, 1),
            ),
        )
        assertEquals(StrategyTrialAction.TEST_CANDIDATE, decision.action)
        assertEquals("yt-untested", decision.candidateProfile?.id)
        assertEquals("yt-safe", controller.activeProfile(ServiceId.YOUTUBE)?.id)
    }

    @Test
    fun controllerKeepsTrialOpenUntilLiveApplyIsConfirmed() {
        val controller = SafeStrategyController(
            listOf(
                profile("yt-safe", ServiceId.YOUTUBE),
                profile("yt-first-alt", ServiceId.YOUTUBE),
                profile("yt-other", ServiceId.YOUTUBE),
            )
        )
        val first = controller.beginTrial(
            ServiceId.YOUTUBE, ServiceHealth.DEGRADED, emptySet(), 1
        )
        assertEquals("yt-first-alt", first.candidateProfile?.id)
        val evidence = mapOf(ServiceId.YOUTUBE to true)
        controller.recordCandidateEvidence(ServiceId.YOUTUBE, "yt-first-alt", evidence, 2)
        val committed = controller.recordCandidateEvidence(
            ServiceId.YOUTUBE, "yt-first-alt", evidence, 3
        )
        assertEquals(StrategyTrialAction.COMMIT_CANDIDATE, committed.action)

        // Commit is only a proposal. Until the live engine confirms apply,
        // another trial must not start and last-known-good must remain intact.
        val whileApplying = controller.beginTrial(
            ServiceId.YOUTUBE, ServiceHealth.DEGRADED, emptySet(), 4
        )
        assertEquals(StrategyTrialAction.NONE, whileApplying.action)
        assertEquals("TRIAL_ALREADY_RUNNING", whileApplying.reason)
        assertEquals("yt-first-alt", whileApplying.candidateProfile?.id)

        controller.confirmLiveApply(ServiceId.YOUTUBE)
        assertEquals("yt-first-alt", controller.activeProfile(ServiceId.YOUTUBE)?.id)

        val next = controller.beginTrial(
            ServiceId.YOUTUBE,
            ServiceHealth.DEGRADED,
            emptySet(),
            5,
            probeEvidence = listOf(
                successfulEvidence(ServiceId.YOUTUBE, "yt-first-alt", 3),
            ),
        )
        assertEquals(StrategyTrialAction.TEST_CANDIDATE, next.action)
        assertEquals("yt-safe", next.candidateProfile?.id)
    }

    @Test
    fun candidateMustPassTargetAndAllHealthyGuardServicesTwice() {
        val controller = SafeStrategyController(
            listOf(
                profile("tg-safe", ServiceId.TELEGRAM),
                profile("tg-alt", ServiceId.TELEGRAM),
                profile("yt-safe", ServiceId.YOUTUBE),
                profile("dc-safe", ServiceId.DISCORD),
            )
        )
        val start = controller.beginTrial(
            ServiceId.TELEGRAM,
            ServiceHealth.DEGRADED,
            setOf(ServiceId.YOUTUBE, ServiceId.DISCORD),
            10_000,
        )
        assertEquals(StrategyTrialAction.TEST_CANDIDATE, start.action)
        assertEquals(setOf(ServiceId.YOUTUBE, ServiceId.DISCORD), start.protectedServices)
        assertEquals("tg-safe", controller.activeProfile(ServiceId.TELEGRAM)?.id)

        val evidence = mapOf(
            ServiceId.TELEGRAM to true,
            ServiceId.YOUTUBE to true,
            ServiceId.DISCORD to true,
        )
        val first = controller.recordCandidateEvidence(ServiceId.TELEGRAM, "tg-alt", evidence, 11_000)
        assertEquals(StrategyTrialAction.WAIT_FOR_CONFIRMATION, first.action)
        assertEquals("tg-safe", controller.activeProfile(ServiceId.TELEGRAM)?.id)

        val second = controller.recordCandidateEvidence(ServiceId.TELEGRAM, "tg-alt", evidence, 12_000)
        assertEquals(StrategyTrialAction.COMMIT_CANDIDATE, second.action)
        assertEquals("tg-alt", controller.activeProfile(ServiceId.TELEGRAM)?.id)
    }

    @Test
    fun healthyGuardFailureRejectsCandidateWithoutChangingLiveProfile() {
        val controller = SafeStrategyController(
            listOf(profile("yt-safe", ServiceId.YOUTUBE), profile("yt-alt", ServiceId.YOUTUBE),
                profile("dc-safe", ServiceId.DISCORD))
        )
        val start = controller.beginTrial(
            ServiceId.YOUTUBE, ServiceHealth.DEGRADED, setOf(ServiceId.DISCORD), 100
        )
        val result = controller.recordCandidateEvidence(
            ServiceId.YOUTUBE, start.candidateProfile!!.id,
            mapOf(ServiceId.YOUTUBE to true, ServiceId.DISCORD to false), 200
        )
        assertEquals(StrategyTrialAction.REJECT_CANDIDATE, result.action)
        assertEquals("yt-safe", controller.activeProfile(ServiceId.YOUTUBE)?.id)
    }

    @Test
    fun failedLiveApplyRollsBackToLastKnownGood() {
        val controller = SafeStrategyController(
            listOf(profile("yt-safe", ServiceId.YOUTUBE), profile("yt-alt", ServiceId.YOUTUBE))
        )
        val start = controller.beginTrial(ServiceId.YOUTUBE, ServiceHealth.DEGRADED, emptySet(), 1)
        val evidence = mapOf(ServiceId.YOUTUBE to true)
        controller.recordCandidateEvidence(ServiceId.YOUTUBE, start.candidateProfile!!.id, evidence, 2)
        controller.recordCandidateEvidence(ServiceId.YOUTUBE, start.candidateProfile.id, evidence, 3)
        val rollback = controller.rollbackAfterLiveFailure(ServiceId.YOUTUBE, 4)
        assertEquals(StrategyTrialAction.ROLLBACK_REQUIRED, rollback.action)
        assertEquals("yt-safe", controller.activeProfile(ServiceId.YOUTUBE)?.id)
    }

    @Test
    fun staleCandidateCannotCommitAnotherTrial() {
        val controller = SafeStrategyController(
            listOf(profile("tg-safe", ServiceId.TELEGRAM), profile("tg-alt", ServiceId.TELEGRAM))
        )
        val start = controller.beginTrial(ServiceId.TELEGRAM, ServiceHealth.DEGRADED, emptySet(), 1)
        val stale = controller.recordCandidateEvidence(
            ServiceId.TELEGRAM, "not-current",
            mapOf(ServiceId.TELEGRAM to true), 2
        )
        assertEquals(StrategyTrialAction.NONE, stale.action)
        assertNotNull(start.candidateProfile)
        assertTrue(controller.activeProfile(ServiceId.TELEGRAM)!!.id == "tg-safe")
    }
    @Test
    fun globalCommitAndRollbackKeepAllServicesOnOneSharedProfile() {
        val profiles = ServiceId.values().flatMap { service ->
            listOf(
                profile("manual-${service.name.lowercase()}", service),
                profile("bbdpi-001-${service.name.lowercase()}", service),
                profile("bbdpi-002-${service.name.lowercase()}", service),
            )
        }
        val controller = SafeStrategyController(profiles)
        val start = controller.beginTrial(
            ServiceId.TELEGRAM, ServiceHealth.DEGRADED, setOf(ServiceId.YOUTUBE, ServiceId.DISCORD), 10
        )
        val candidate = start.candidateProfile!!
        val evidence = ServiceId.values().associateWith { true }
        controller.recordCandidateEvidence(ServiceId.TELEGRAM, candidate.id, evidence, 11)
        controller.recordCandidateEvidence(ServiceId.TELEGRAM, candidate.id, evidence, 12)
        controller.confirmGlobalLiveApply(candidate)

        assertTrue(controller.activeProfile(ServiceId.YOUTUBE)!!.id.startsWith("bbdpi-001"))
        assertTrue(controller.activeProfile(ServiceId.DISCORD)!!.id.startsWith("bbdpi-001"))
        assertTrue(controller.activeProfile(ServiceId.TELEGRAM)!!.id.startsWith("bbdpi-001"))

        val next = controller.beginTrial(
            ServiceId.TELEGRAM, ServiceHealth.DEGRADED, setOf(ServiceId.YOUTUBE, ServiceId.DISCORD), 20
        )
        val second = next.candidateProfile!!
        controller.recordCandidateEvidence(ServiceId.TELEGRAM, second.id, evidence, 21)
        controller.recordCandidateEvidence(ServiceId.TELEGRAM, second.id, evidence, 22)
        controller.rollbackGlobalAfterLiveFailure(23)

        assertTrue(controller.activeProfile(ServiceId.YOUTUBE)!!.id.startsWith("bbdpi-001"))
        assertTrue(controller.activeProfile(ServiceId.DISCORD)!!.id.startsWith("bbdpi-001"))
        assertTrue(controller.activeProfile(ServiceId.TELEGRAM)!!.id.startsWith("bbdpi-001"))
    }

    @Test
    fun verifiedStartupProfileBecomesActiveAndLastKnownGoodBaseline() {
        val controller = SafeStrategyController(
            listOf(
                profile("yt-default", ServiceId.YOUTUBE),
                profile("yt-selected", ServiceId.YOUTUBE),
                profile("dc-default", ServiceId.DISCORD),
            )
        )
        val adopted = controller.adoptVerifiedProfiles(
            mapOf(ServiceId.YOUTUBE to profile("yt-selected", ServiceId.YOUTUBE))
        )
        assertEquals(setOf(ServiceId.YOUTUBE), adopted)
        assertEquals("yt-selected", controller.activeProfile(ServiceId.YOUTUBE)?.id)

        val trial = controller.beginTrial(
            ServiceId.YOUTUBE, ServiceHealth.DEGRADED, emptySet(), 10
        )
        assertEquals("yt-default", trial.candidateProfile?.id)
        val evidence = mapOf(ServiceId.YOUTUBE to true)
        controller.recordCandidateEvidence(ServiceId.YOUTUBE, "yt-default", evidence, 11)
        controller.recordCandidateEvidence(ServiceId.YOUTUBE, "yt-default", evidence, 12)
        val rollback = controller.rollbackAfterLiveFailure(ServiceId.YOUTUBE, 13)
        assertEquals("yt-selected", rollback.activeProfile?.id)
        assertEquals("yt-selected", controller.activeProfile(ServiceId.YOUTUBE)?.id)
    }

    @Test
    fun unknownStartupProfileCannotReplaceControllerBaseline() {
        val controller = SafeStrategyController(
            listOf(profile("yt-default", ServiceId.YOUTUBE))
        )
        val adopted = controller.adoptVerifiedProfiles(
            mapOf(ServiceId.YOUTUBE to profile("not-in-catalog", ServiceId.YOUTUBE))
        )
        assertTrue(adopted.isEmpty())
        assertEquals("yt-default", controller.activeProfile(ServiceId.YOUTUBE)?.id)
    }

}
