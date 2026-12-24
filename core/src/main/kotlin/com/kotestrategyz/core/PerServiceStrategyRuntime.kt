package com.kotestrategyz.core

/** A native engine instance dedicated to exactly one service. */
interface PerServiceEngine : AutoCloseable {
    fun start(profile: StrategyProfile): Boolean
    fun probe(service: ServiceId): Boolean

    /**
     * Override in the Android adapter with a real service-specific request
     * through this engine's local SOCKS endpoint. The fallback is only an
     * engine liveness probe and must not be presented as end-to-end traffic.
     */
    fun probeResult(service: ServiceId, profile: StrategyProfile): ProbeResult {
        val startedAt = System.nanoTime()
        val passed = probe(service)
        val elapsedMs = (System.nanoTime() - startedAt).coerceAtLeast(0L) / 1_000_000L
        return ProbeResult(
            service = service,
            profileId = profile.id,
            passed = passed,
            latencyMs = elapsedMs,
            checkedAtEpochMs = System.currentTimeMillis(),
            detail = if (passed) "ENGINE_LIVENESS_ONLY" else "ENGINE_LIVENESS_FAILED",
        )
    }

    fun stop()
    override fun close() = stop()
}

/** Factory must return a fresh, isolated native context for the requested service. */
fun interface PerServiceEngineFactory {
    fun create(service: ServiceId): PerServiceEngine
}

data class PerServiceStrategyState(
    val service: ServiceId,
    val activeProfile: StrategyProfile?,
    val lastKnownGoodProfile: StrategyProfile?,
    val running: Boolean,
    val consecutiveFailures: Int = 0,
    val lastError: String? = null,
)

data class StrategyApplyResult(
    val applied: Boolean,
    val service: ServiceId,
    val activeProfile: StrategyProfile?,
    val reason: String,
)

/**
 * Coordinates one independent engine slot per service.
 *
 * Candidate validation happens in a fresh engine instance. Only after all
 * candidate probes pass is that instance promoted into the selected service's
 * slot; other service engines are never stopped, reconfigured or restarted.
 */
class PerServiceStrategyRuntime(
    profiles: List<StrategyProfile>,
    private val engineFactory: PerServiceEngineFactory,
    private val confirmationsToCommit: Int = 2,
    private val failuresBeforeRollback: Int = 2,
) : AutoCloseable {
    private data class Slot(
        var engine: PerServiceEngine? = null,
        var active: StrategyProfile? = null,
        var lastKnownGood: StrategyProfile? = null,
        var failures: Int = 0,
        var lastError: String? = null,
    )

    private val byService = profiles.groupBy { it.service }
    private val slots = ServiceId.values().associateWith { Slot() }.toMutableMap()

    init {
        require(confirmationsToCommit > 0)
        require(failuresBeforeRollback > 0)
        byService.forEach { (service, items) ->
            require(items.map { it.id }.distinct().size == items.size) {
                "Duplicate profile id for $service"
            }
        }
    }

    @Synchronized
    fun start(service: ServiceId): StrategyApplyResult {
        val slot = slots.getValue(service)
        if (slot.engine != null) {
            return StrategyApplyResult(true, service, slot.active, "ALREADY_RUNNING")
        }
        val profile = slot.active ?: byService[service].orEmpty().firstOrNull()
            ?: return StrategyApplyResult(false, service, null, "NO_PROFILE")
        val engine = engineFactory.create(service)
        if (!runCatching { engine.start(profile) }.getOrDefault(false)) {
            runCatching { engine.close() }
            slot.lastError = "ENGINE_START_FAILED"
            return StrategyApplyResult(false, service, slot.active, slot.lastError!!)
        }
        slot.engine = engine
        slot.active = profile
        slot.lastKnownGood = profile
        slot.failures = 0
        slot.lastError = null
        return StrategyApplyResult(true, service, profile, "STARTED")
    }

    @Synchronized
    fun applyCandidate(service: ServiceId, profileId: String): StrategyApplyResult {
        val slot = slots.getValue(service)
        val candidate = byService[service].orEmpty().firstOrNull { it.id == profileId }
            ?: return StrategyApplyResult(false, service, slot.active, "UNKNOWN_PROFILE")
        if (candidate.id == slot.active?.id) {
            return StrategyApplyResult(true, service, slot.active, "ALREADY_ACTIVE")
        }
        val candidateEngine = engineFactory.create(service)
        val started = runCatching { candidateEngine.start(candidate) }.getOrDefault(false)
        if (!started) {
            runCatching { candidateEngine.close() }
            return StrategyApplyResult(false, service, slot.active, "CANDIDATE_START_FAILED")
        }

        repeat(confirmationsToCommit) {
            val measured = runCatching { candidateEngine.probeResult(service, candidate) }.getOrNull()
            if (measured == null ||
                measured.service != service ||
                measured.profileId != candidate.id ||
                !measured.passed
            ) {
                runCatching { candidateEngine.close() }
                return StrategyApplyResult(false, service, slot.active, "CANDIDATE_PROBE_FAILED")
            }
        }

        val previous = slot.engine
        val previousProfile = slot.active
        slot.engine = candidateEngine
        slot.active = candidate
        slot.lastKnownGood = previousProfile ?: slot.lastKnownGood
        slot.failures = 0
        slot.lastError = null
        runCatching { previous?.close() }
        return StrategyApplyResult(true, service, candidate, "CANDIDATE_PROMOTED_FOR_SERVICE_ONLY")
    }

    @Synchronized
    fun recordLiveProbe(service: ServiceId, passed: Boolean): StrategyApplyResult {
        val slot = slots.getValue(service)
        if (slot.engine == null || slot.active == null) {
            return StrategyApplyResult(false, service, slot.active, "SERVICE_ENGINE_NOT_RUNNING")
        }
        if (passed) {
            slot.failures = 0
            slot.lastError = null
            return StrategyApplyResult(true, service, slot.active, "HEALTHY")
        }

        slot.failures++
        if (slot.failures < failuresBeforeRollback) {
            return StrategyApplyResult(false, service, slot.active, "WAITING_FOR_FAILURE_CONFIRMATION")
        }
        val fallback = slot.lastKnownGood
            ?: return StrategyApplyResult(false, service, slot.active, "NO_LAST_KNOWN_GOOD")
        val fallbackEngine = engineFactory.create(service)
        val started = runCatching { fallbackEngine.start(fallback) }.getOrDefault(false)
        val verified = started && repeatProbe(fallbackEngine, service)
        if (!verified) {
            runCatching { fallbackEngine.close() }
            slot.lastError = "ROLLBACK_FAILED"
            return StrategyApplyResult(false, service, slot.active, slot.lastError!!)
        }
        val failedEngine = slot.engine
        slot.engine = fallbackEngine
        slot.active = fallback
        slot.failures = 0
        slot.lastError = "ROLLED_BACK_AFTER_LIVE_FAILURE"
        runCatching { failedEngine?.close() }
        return StrategyApplyResult(true, service, fallback, "ROLLED_BACK")
    }

    /**
     * Feeds measured service traffic health into the rollback controller.
     * Snapshots for a stale profile are ignored so a late probe cannot roll
     * back a newer strategy selection.
     */
    @Synchronized
    fun recordTrafficHealth(health: TrafficHealthSnapshot): StrategyApplyResult {
        val slot = slots.getValue(health.service)
        if (slot.active?.id != health.profileId) {
            return StrategyApplyResult(false, health.service, slot.active, "STALE_PROFILE_HEALTH")
        }
        return when (health.health) {
            TrafficHealth.WARMING_UP ->
                StrategyApplyResult(false, health.service, slot.active, "WAITING_FOR_HEALTH_SAMPLES")
            TrafficHealth.HEALTHY -> recordLiveProbe(health.service, passed = true)
            TrafficHealth.DEGRADED, TrafficHealth.UNAVAILABLE ->
                recordLiveProbe(health.service, passed = false)
        }
    }

    @Synchronized
    fun snapshot(service: ServiceId): PerServiceStrategyState {
        val slot = slots.getValue(service)
        return PerServiceStrategyState(
            service, slot.active, slot.lastKnownGood, slot.engine != null,
            slot.failures, slot.lastError,
        )
    }

    @Synchronized
    override fun close() {
        slots.values.forEach { slot ->
            runCatching { slot.engine?.close() }
            slot.engine = null
        }
    }

    private fun repeatProbe(engine: PerServiceEngine, service: ServiceId): Boolean {
        repeat(confirmationsToCommit) {
            if (!runCatching { engine.probe(service) }.getOrDefault(false)) return false
        }
        return true
    }
}
