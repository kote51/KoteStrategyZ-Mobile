package com.kotestrategyz.core

/** Ordered end-to-end gates used by the local strategy tester. */
enum class StrategyProbeStage { DNS, TCP, TLS, HTTP }

enum class StrategyProbeStatus { PASS, FAIL, SKIPPED }

data class StrategyProbeStep(
    val stage: StrategyProbeStage,
    val status: StrategyProbeStatus,
    val latencyMs: Long? = null,
) {
    init {
        require(latencyMs == null || latencyMs >= 0)
    }
}

data class StrategyProbeEvidence(
    val service: ServiceId,
    val strategyProfileId: String,
    val steps: List<StrategyProbeStep>,
    val completedAtMs: Long,
    val consecutiveFailures: Int = 0,
    val cooldownUntilMs: Long? = null,
) {
    init {
        require(strategyProfileId.isNotBlank())
        require(completedAtMs >= 0)
        require(consecutiveFailures >= 0)
        require(cooldownUntilMs == null || cooldownUntilMs >= 0)
    }
}

/**
 * Portable decision logic only: it never opens sockets, changes engine arguments,
 * restarts a worker, or changes the VPN/TUN owner. Android supplies probe evidence.
 */
object AutoStrategyTestPolicy {
    private val requiredStages = StrategyProbeStage.values().toList()

    fun isEndToEndSuccess(evidence: StrategyProbeEvidence): Boolean =
        evidence.steps.map { it.stage } == requiredStages &&
            evidence.steps.all { it.status == StrategyProbeStatus.PASS }

    fun probeOrder(
        candidates: List<StrategyProfile>,
        service: ServiceId,
        evidence: List<StrategyProbeEvidence>,
        nowMs: Long,
        lastKnownGoodProfileId: String? = null,
    ): List<StrategyProfile> {
        require(nowMs >= 0)
        val eligible = candidates
            .filter { it.service == service && it.id.isNotBlank() }
            .distinctBy { it.id }
            .filter { candidate ->
                val latest = evidence
                    .asSequence()
                    .filter { it.service == service && it.strategyProfileId == candidate.id }
                    .maxByOrNull { it.completedAtMs }
                latest?.cooldownUntilMs?.let { nowMs < it } != true
            }

        fun latestFor(id: String) = evidence
            .asSequence()
            .filter { it.service == service && it.strategyProfileId == id }
            .maxByOrNull { it.completedAtMs }

        val byId = eligible.associateBy { it.id }
        val ordered = LinkedHashMap<String, StrategyProfile>()

        // Revalidate the last known good first; historical success is not a live guarantee.
        lastKnownGoodProfileId?.let(byId::get)?.let { candidate ->
            val previous = latestFor(candidate.id)
            if (previous == null || isEndToEndSuccess(previous)) {
                ordered[candidate.id] = candidate
            }
        }

        // Try never-tested candidates before repeating known failures.
        eligible.filter { latestFor(it.id) == null }
            .forEach { ordered[it.id] = it }

        // Then retry recently successful candidates, fastest fully measured path first.
        // Missing timings must never be treated as zero-latency wins.
        fun latencyScore(candidate: StrategyProfile): Long {
            val steps = latestFor(candidate.id)!!.steps
            if (steps.any { it.latencyMs == null }) return Long.MAX_VALUE
            return steps.sumOf { it.latencyMs!! }
        }
        eligible.filter { latestFor(it.id)?.let(::isEndToEndSuccess) == true }
            .sortedWith(compareBy<StrategyProfile> { latencyScore(it) }.thenBy { it.id })
            .forEach { ordered[it.id] = it }

        // Failed candidates are last, after cooldown expiry, with fewer failures first.
        eligible.filter { latestFor(it.id)?.let(::isEndToEndSuccess) == false }
            .sortedWith(compareBy<StrategyProfile> { latestFor(it.id)!!.consecutiveFailures }
                .thenBy { it.id })
            .forEach { ordered[it.id] = it }

        return ordered.values.toList()
    }
}
