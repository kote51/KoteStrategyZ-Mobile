package com.kotestrategyz.core

import kotlin.math.ceil

/** Health classification derived from service-specific end-to-end probe results. */
enum class TrafficHealth { WARMING_UP, HEALTHY, DEGRADED, UNAVAILABLE }

data class TrafficHealthPolicy(
    val windowSize: Int = 8,
    val minimumSamples: Int = 4,
    val minimumSuccessRatio: Double = 0.75,
    val maximumMedianLatencyMs: Long = 2_500,
    val latencyRegressionRatio: Double = 2.0,
) {
    init {
        require(windowSize >= 2)
        require(minimumSamples in 2..windowSize)
        require(minimumSuccessRatio in 0.0..1.0)
        require(maximumMedianLatencyMs > 0)
        require(latencyRegressionRatio > 1.0)
    }
}

data class TrafficHealthSnapshot(
    val service: ServiceId,
    val profileId: String,
    val health: TrafficHealth,
    val samples: Int,
    val successes: Int,
    val successRatio: Double?,
    val medianLatencyMs: Long?,
    val baselineMedianLatencyMs: Long?,
)

/**
 * Per-service/per-profile rolling quality monitor.
 *
 * Feed this only results from real service endpoints through the candidate or
 * active engine. It intentionally does not infer a service from a generic
 * internet check. The caller owns scheduling and decides when DEGRADED or
 * UNAVAILABLE should trigger PerServiceStrategyRuntime.recordLiveProbe().
 */
class ServiceTrafficHealthMonitor(
    private val policy: TrafficHealthPolicy = TrafficHealthPolicy(),
) {
    private data class Key(val service: ServiceId, val profileId: String)
    private val samples = mutableMapOf<Key, ArrayDeque<ProbeResult>>()
    private val baselines = mutableMapOf<Key, Long>()

    @Synchronized
    fun setBaseline(service: ServiceId, profileId: String, medianLatencyMs: Long) {
        require(profileId.isNotBlank())
        require(medianLatencyMs >= 0)
        baselines[Key(service, profileId)] = medianLatencyMs
    }

    @Synchronized
    fun observe(result: ProbeResult): TrafficHealthSnapshot {
        val key = Key(result.service, result.profileId)
        val window = samples.getOrPut(key) { ArrayDeque() }
        window.addLast(result)
        while (window.size > policy.windowSize) window.removeFirst()
        return snapshot(result.service, result.profileId)
    }

    @Synchronized
    fun snapshot(service: ServiceId, profileId: String): TrafficHealthSnapshot {
        require(profileId.isNotBlank())
        val key = Key(service, profileId)
        val window = samples[key].orEmpty().toList()
        val successes = window.count { it.passed }
        val ratio = if (window.isEmpty()) null else successes.toDouble() / window.size
        val latency = median(window.filter { it.passed }.mapNotNull { it.latencyMs })
        val baseline = baselines[key]
        val health = when {
            window.size < policy.minimumSamples -> TrafficHealth.WARMING_UP
            successes == 0 -> TrafficHealth.UNAVAILABLE
            ratio!! < policy.minimumSuccessRatio -> TrafficHealth.DEGRADED
            latency != null && latency > policy.maximumMedianLatencyMs -> TrafficHealth.DEGRADED
            latency != null && baseline != null && baseline > 0 &&
                latency.toDouble() / baseline > policy.latencyRegressionRatio -> TrafficHealth.DEGRADED
            else -> TrafficHealth.HEALTHY
        }
        return TrafficHealthSnapshot(
            service, profileId, health, window.size, successes, ratio, latency, baseline,
        )
    }

    @Synchronized
    fun clear(service: ServiceId, profileId: String) {
        val key = Key(service, profileId)
        samples.remove(key)
        baselines.remove(key)
    }

    private fun median(values: List<Long>): Long? {
        if (values.isEmpty()) return null
        val sorted = values.sorted()
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[middle]
        else (sorted[middle - 1] + sorted[middle]) / 2
    }
}
