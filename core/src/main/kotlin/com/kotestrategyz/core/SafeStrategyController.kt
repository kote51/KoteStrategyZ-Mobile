package com.kotestrategyz.core

enum class StrategyTrialAction {
    NONE,
    TEST_CANDIDATE,
    WAIT_FOR_CONFIRMATION,
    REJECT_CANDIDATE,
    COMMIT_CANDIDATE,
    ROLLBACK_REQUIRED,
}

data class StrategyTrialDecision(
    val action: StrategyTrialAction,
    val service: ServiceId,
    val activeProfile: StrategyProfile?,
    val candidateProfile: StrategyProfile? = null,
    val protectedServices: Set<ServiceId> = emptySet(),
    val reason: String = "",
)

/**
 * Safe strategy selection gate.
 *
 * A candidate is tested away from the live engine. It is not promoted until
 * the affected service and every service that was healthy at trial start pass
 * two complete rounds. The currently active profile remains untouched during
 * candidate tests. A post-apply failure can explicitly roll back to last-known-good.
 */
class SafeStrategyController(
    profiles: List<StrategyProfile>,
    private val confirmationsToCommit: Int = 2,
    private val candidateCooldownMillis: Long = 300_000L,
) {
    private data class Trial(
        val baselineId: String,
        val candidate: StrategyProfile,
        val protectedServices: Set<ServiceId>,
        var confirmations: Int = 0,
    )

    private val byService = profiles.groupBy { it.service }
    private val active = mutableMapOf<ServiceId, String>()
    private val lastKnownGood = mutableMapOf<ServiceId, String>()
    private val trials = mutableMapOf<ServiceId, Trial>()
    private val cooldownUntil = mutableMapOf<Pair<ServiceId, String>, Long>()

    init {
        require(confirmationsToCommit > 0)
        require(candidateCooldownMillis >= 0)
        byService.forEach { (service, items) ->
            require(items.map { it.id }.distinct().size == items.size) {
                "Duplicate profile id for $service"
            }
            items.firstOrNull()?.let {
                active[service] = it.id
                lastKnownGood[service] = it.id
            }
        }
    }

    @Synchronized
    fun activeProfile(service: ServiceId): StrategyProfile? =
        byService[service].orEmpty().firstOrNull { it.id == active[service] }

    /**
     * Aligns the controller baseline with profiles that actually passed live startup verification.
     * Unknown or mismatched profiles are ignored; unverified services retain their last-known-good state.
     */
    @Synchronized
    fun adoptVerifiedProfiles(profiles: Map<ServiceId, StrategyProfile>): Set<ServiceId> {
        val adopted = LinkedHashSet<ServiceId>()
        profiles.forEach { (service, profile) ->
            val known = byService[service].orEmpty().firstOrNull {
                it.id == profile.id && it.engineArgs == profile.engineArgs
            } ?: return@forEach
            active[service] = known.id
            lastKnownGood[service] = known.id
            trials.remove(service)
            adopted += service
        }
        return adopted
    }

    @Synchronized
    fun beginTrial(
        service: ServiceId,
        health: ServiceHealth,
        healthyServices: Set<ServiceId>,
        nowEpochMs: Long,
        probeEvidence: List<StrategyProbeEvidence> = emptyList(),
    ): StrategyTrialDecision {
        val current = activeProfile(service)
        if (health != ServiceHealth.DEGRADED) {
            return StrategyTrialDecision(StrategyTrialAction.NONE, service, current, reason = "SERVICE_NOT_DEGRADED")
        }
        trials[service]?.let { running ->
            return StrategyTrialDecision(
                StrategyTrialAction.NONE,
                service,
                current,
                running.candidate,
                running.protectedServices,
                "TRIAL_ALREADY_RUNNING",
            )
        }

        // Use measured end-to-end evidence to order candidates. The active
        // profile is never trialed against itself; controller cooldowns are
        // applied in addition to evidence-provided cooldowns.
        val eligible = AutoStrategyTestPolicy.probeOrder(
            candidates = byService[service].orEmpty(),
            service = service,
            evidence = probeEvidence,
            nowMs = nowEpochMs,
            lastKnownGoodProfileId = lastKnownGood[service],
        )
        val candidate = eligible.firstOrNull { profile ->
            profile.id != active[service] &&
                (cooldownUntil[service to profile.id] ?: Long.MIN_VALUE) <= nowEpochMs
        } ?: return StrategyTrialDecision(
            StrategyTrialAction.NONE, service, current, reason = "NO_ELIGIBLE_CANDIDATE"
        )

        val protected = healthyServices - service
        trials[service] = Trial(
            baselineId = current?.id ?: "",
            candidate = candidate,
            protectedServices = protected,
        )
        return StrategyTrialDecision(
            StrategyTrialAction.TEST_CANDIDATE,
            service,
            current,
            candidate,
            protected,
            "ISOLATED_CANDIDATE_TEST",
        )
    }

    @Synchronized
    fun recordCandidateEvidence(
        service: ServiceId,
        candidateProfileId: String,
        results: Map<ServiceId, Boolean>,
        nowEpochMs: Long,
    ): StrategyTrialDecision {
        val trial = trials[service]
            ?: return StrategyTrialDecision(
                StrategyTrialAction.NONE, service, activeProfile(service), reason = "NO_ACTIVE_TRIAL"
            )
        if (trial.candidate.id != candidateProfileId) {
            return StrategyTrialDecision(
                StrategyTrialAction.NONE, service, activeProfile(service), trial.candidate,
                trial.protectedServices, "STALE_CANDIDATE_RESULT"
            )
        }

        val required = trial.protectedServices + service
        if (!results.keys.containsAll(required)) {
            return StrategyTrialDecision(
                StrategyTrialAction.WAIT_FOR_CONFIRMATION, service, activeProfile(service),
                trial.candidate, trial.protectedServices, "INCOMPLETE_SERVICE_EVIDENCE"
            )
        }

        val failed = required.filterNot { results[it] == true }
        if (failed.isNotEmpty()) {
            cooldownUntil[service to trial.candidate.id] = nowEpochMs + candidateCooldownMillis
            trials.remove(service)
            return StrategyTrialDecision(
                StrategyTrialAction.REJECT_CANDIDATE, service, activeProfile(service),
                trial.candidate, trial.protectedServices,
                "CANDIDATE_FAILED_SERVICES:" + failed.joinToString(",") { it.name }
            )
        }

        trial.confirmations += 1
        if (trial.confirmations < confirmationsToCommit) {
            return StrategyTrialDecision(
                StrategyTrialAction.WAIT_FOR_CONFIRMATION, service, activeProfile(service),
                trial.candidate, trial.protectedServices, "PASS_ROUND_${trial.confirmations}"
            )
        }

        active[service] = trial.candidate.id
        return StrategyTrialDecision(
            StrategyTrialAction.COMMIT_CANDIDATE, service, trial.candidate,
            trial.candidate, trial.protectedServices, "ALL_REQUIRED_SERVICES_PASSED"
        )
    }

    @Synchronized
    fun confirmLiveApply(service: ServiceId) {
        active[service]?.let { lastKnownGood[service] = it }
        trials.remove(service)
    }

    @Synchronized
    fun confirmGlobalLiveApply(profile: StrategyProfile) {
        val profileFamily = profile.id.substringBeforeLast("-")
        ServiceId.values().forEach { service ->
            val matching = byService[service].orEmpty().firstOrNull {
                it.id.substringBeforeLast("-") == profileFamily
            }
            if (matching != null) {
                active[service] = matching.id
                lastKnownGood[service] = matching.id
                trials.remove(service)
            }
        }
    }

    @Synchronized
    fun rollbackGlobalAfterLiveFailure(nowEpochMs: Long): Map<ServiceId, StrategyProfile?> {
        val restored = LinkedHashMap<ServiceId, StrategyProfile?>()
        ServiceId.values().forEach { service ->
            val failedId = active[service]
            val previousId = lastKnownGood[service]
            if (failedId != null && previousId != null && failedId != previousId) {
                cooldownUntil[service to failedId] = nowEpochMs + candidateCooldownMillis
                active[service] = previousId
            }
            trials.remove(service)
            restored[service] = activeProfile(service)
        }
        return restored
    }

    @Synchronized
    fun rollbackAfterLiveFailure(service: ServiceId, nowEpochMs: Long): StrategyTrialDecision {
        val failedId = active[service]
        val previousId = lastKnownGood[service]
        val profiles = byService[service].orEmpty()
        if (failedId != null && previousId != null && failedId != previousId) {
            cooldownUntil[service to failedId] = nowEpochMs + candidateCooldownMillis
            active[service] = previousId
        }
        trials.remove(service)
        val restored = profiles.firstOrNull { it.id == active[service] }
        return StrategyTrialDecision(
            StrategyTrialAction.ROLLBACK_REQUIRED,
            service,
            restored,
            profiles.firstOrNull { it.id == failedId },
            reason = if (restored == null) "NO_LAST_KNOWN_GOOD" else "RESTORE_LAST_KNOWN_GOOD",
        )
    }

    @Synchronized
    fun cancelTrial(service: ServiceId, nowEpochMs: Long, reason: String): StrategyTrialDecision {
        val trial = trials.remove(service)
            ?: return StrategyTrialDecision(StrategyTrialAction.NONE, service, activeProfile(service), reason = "NO_ACTIVE_TRIAL")
        cooldownUntil[service to trial.candidate.id] = nowEpochMs + candidateCooldownMillis
        return StrategyTrialDecision(
            StrategyTrialAction.REJECT_CANDIDATE,
            service,
            activeProfile(service),
            trial.candidate,
            trial.protectedServices,
            reason,
        )
    }
}
