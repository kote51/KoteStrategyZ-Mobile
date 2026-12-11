package com.kotestrategyz.core

enum class ServiceHealth { UNKNOWN, HEALTHY, DEGRADED }

data class ServiceHealthState(
    val service: ServiceId,
    val health: ServiceHealth = ServiceHealth.UNKNOWN,
    val consecutiveFailures: Int = 0,
    val consecutiveSuccesses: Int = 0,
    val lastCheckedAtEpochMs: Long? = null,
    val lastLatencyMs: Long? = null,
    val lastDetail: String? = null,
    val baselineLatencyMs: Long? = null,
) {
    init {
        require(consecutiveFailures >= 0)
        require(consecutiveSuccesses >= 0)
        require(lastLatencyMs == null || lastLatencyMs >= 0)
        require(baselineLatencyMs == null || baselineLatencyMs >= 0)
    }
}

enum class HealthTransition { NO_CHANGE, BECAME_HEALTHY, BECAME_DEGRADED, IGNORED_STALE_RESULT }

data class ServiceHealthDecision(
    val state: ServiceHealthState,
    val transition: HealthTransition,
)

/**
 * Hysteresis-based health tracking. Each service has its own state; a failing
 * Telegram probe cannot mark YouTube or Discord unhealthy. Successful probes
 * also maintain a latency baseline; sustained latency regression counts as a
 * failed health sample even when the endpoint eventually responds.
 */
class ServiceHealthPolicy(
    private val failuresToDegrade: Int = 2,
    private val successesToRecover: Int = 2,
    private val maxLatencyMs: Long = 3500,
    private val latencyRegressionRatio: Double = 2.0,
) {
    init {
        require(failuresToDegrade > 0)
        require(successesToRecover > 0)
        require(maxLatencyMs > 0)
        require(latencyRegressionRatio > 1.0)
    }

    fun apply(previous: ServiceHealthState, result: ProbeResult): ServiceHealthDecision {
        require(previous.service == result.service)
        if (previous.lastCheckedAtEpochMs != null &&
            result.checkedAtEpochMs < previous.lastCheckedAtEpochMs
        ) {
            return ServiceHealthDecision(previous, HealthTransition.IGNORED_STALE_RESULT)
        }

        val latency = result.latencyMs
        val latencyDegraded = result.passed && latency != null && (
            latency > maxLatencyMs ||
                (previous.baselineLatencyMs?.let { baseline ->
                    baseline > 0 && latency.toDouble() > baseline.toDouble() * latencyRegressionRatio
                } == true)
            )
        val passed = result.passed && !latencyDegraded
        val detail = if (latencyDegraded) {
            "LATENCY_DEGRADED:${result.detail.orEmpty()}"
        } else {
            result.detail
        }

        val next = if (passed) {
            val successes = previous.consecutiveSuccesses + 1
            val recovered = previous.health != ServiceHealth.HEALTHY &&
                successes >= successesToRecover
            val nextBaseline = when {
                latency == null -> previous.baselineLatencyMs
                previous.baselineLatencyMs == null -> latency
                else -> ((previous.baselineLatencyMs * 3) + latency) / 4
            }
            previous.copy(
                health = if (recovered) ServiceHealth.HEALTHY else previous.health,
                consecutiveFailures = 0,
                consecutiveSuccesses = successes,
                lastCheckedAtEpochMs = result.checkedAtEpochMs,
                lastLatencyMs = latency,
                lastDetail = detail,
                baselineLatencyMs = nextBaseline,
            )
        } else {
            val failures = previous.consecutiveFailures + 1
            val degraded = previous.health != ServiceHealth.DEGRADED &&
                failures >= failuresToDegrade
            previous.copy(
                health = if (degraded) ServiceHealth.DEGRADED else previous.health,
                consecutiveFailures = failures,
                consecutiveSuccesses = 0,
                lastCheckedAtEpochMs = result.checkedAtEpochMs,
                lastLatencyMs = latency,
                lastDetail = detail,
            )
        }

        val transition = when {
            previous.health != ServiceHealth.HEALTHY && next.health == ServiceHealth.HEALTHY ->
                HealthTransition.BECAME_HEALTHY
            previous.health != ServiceHealth.DEGRADED && next.health == ServiceHealth.DEGRADED ->
                HealthTransition.BECAME_DEGRADED
            else -> HealthTransition.NO_CHANGE
        }
        return ServiceHealthDecision(next, transition)
    }
}
