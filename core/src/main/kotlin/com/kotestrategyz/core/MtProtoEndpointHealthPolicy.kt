package com.kotestrategyz.core

/**
 * Endpoint-scoped health and bounded TCP connect-time policy for MTProto.
 *
 * Keys include the selected underlay generation, so latency and failures from
 * one physical network or AWG generation cannot poison another.
 */
data class MtProtoEndpointKey(
    val networkGeneration: String,
    val dcId: Int,
    val transport: TelegramTransportId,
    val hostname: String,
    val address: String,
    val port: Int = 443,
    val stage: String = TCP_CONNECT_STAGE,
) {
    init {
        require(networkGeneration.isNotBlank())
        require(dcId > 0)
        require(hostname.isNotBlank())
        require(address.isNotBlank())
        require(port in 1..65535)
        require(stage.isNotBlank())
    }

    companion object {
        const val TCP_CONNECT_STAGE = "tcp_connect"
    }
}

enum class MtProtoEndpointFailureKind(val countsAgainstEndpoint: Boolean) {
    TCP_CONNECT_TIMEOUT(true),
    TCP_CONNECTION_REFUSED(false),
    TCP_NETWORK_UNREACHABLE(false),

    // Local routing/lifecycle failures are not evidence that the remote IP is bad.
    LOCAL_BIND_FAILURE(false),
    SOURCE_VERIFICATION_FAILURE(false),
    NETWORK_CHANGED(false),
    CANCELLED(false),
    DNS_FAILURE(false),
    TLS_HANDSHAKE_FAILURE(false),
    PROTOCOL_FAILURE(false),
}

data class MtProtoEndpointHealthSnapshot(
    val consecutiveFailures: Int,
    val remainingCooldownMs: Long,
    val ewmaConnectLatencyMs: Long?,
    val connectTimeoutMillis: Int,
)

/**
 * Bounded per-endpoint failure threshold and adaptive TCP connect timeout.
 *
 * Only classified remote TCP connect failures count toward the threshold.
 * The policy is deliberately in-memory; its keys are tied to the active
 * underlay generation and must not be persisted across network changes.
 */
class MtProtoEndpointHealthPolicy(
    private val nowMs: () -> Long,
    private val failureWindowMs: Long = 60_000L,
    private val failureThreshold: Int = 3,
    private val cooldownMs: Long = 25_000L,
    private val cooldownProbeIntervalMs: Long = 10_000L,
    private val defaultConnectTimeoutMs: Int = 3_000,
    private val minConnectTimeoutMs: Int = 1_500,
    private val maxConnectTimeoutMs: Int = 8_000,
    private val ewmaAlpha: Double = 0.25,
    private val maxEntries: Int = 256,
) {
    private data class Record(
        var failures: Int = 0,
        var windowStartedAtMs: Long = Long.MIN_VALUE,
        var cooldownUntilMs: Long = 0L,
        var nextCooldownProbeAtMs: Long = 0L,
        var ewmaConnectLatencyMs: Double? = null,
        var connectSamples: Int = 0,
        var lastUpdatedAtMs: Long = 0L,
    )

    private val records = LinkedHashMap<MtProtoEndpointKey, Record>(16, 0.75f, true)

    init {
        require(failureWindowMs > 0L)
        require(failureThreshold > 0)
        require(cooldownMs > 0L)
        require(cooldownProbeIntervalMs > 0L)
        require(minConnectTimeoutMs > 0)
        require(defaultConnectTimeoutMs in minConnectTimeoutMs..maxConnectTimeoutMs)
        require(maxConnectTimeoutMs >= defaultConnectTimeoutMs)
        require(ewmaAlpha > 0.0 && ewmaAlpha <= 1.0)
        require(maxEntries > 0)
    }

    @Synchronized
    fun isCoolingDown(key: MtProtoEndpointKey): Boolean =
        remainingCooldownMs(key) > 0L

    @Synchronized
    fun remainingCooldownMs(key: MtProtoEndpointKey): Long {
        val now = nowMs()
        val record = records[key] ?: return 0L
        record.lastUpdatedAtMs = now
        val remaining = (record.cooldownUntilMs - now).coerceAtLeast(0L)
        if (remaining == 0L && record.cooldownUntilMs > 0L) {
            record.cooldownUntilMs = 0L
            record.failures = 0
            record.windowStartedAtMs = Long.MIN_VALUE
        }
        return remaining
    }

    /**
     * Allow one real endpoint probe every bounded interval during cooldown,
     * so a recovered Telegram DC is rediscovered before the cache expires.
     */
    @Synchronized
    fun shouldProbeDuringCooldown(key: MtProtoEndpointKey): Boolean {
        val now = nowMs()
        val record = records[key] ?: return true
        if (record.cooldownUntilMs <= now) return true
        if (record.nextCooldownProbeAtMs > now) return false
        record.nextCooldownProbeAtMs = now + cooldownProbeIntervalMs
        return true
    }

    @Synchronized
    fun connectTimeoutMillis(key: MtProtoEndpointKey): Int {
        val record = records[key] ?: return defaultConnectTimeoutMs
        record.lastUpdatedAtMs = nowMs()
        val ewma = record.ewmaConnectLatencyMs ?: return defaultConnectTimeoutMs
        if (record.connectSamples < MIN_ADAPTIVE_SAMPLES) return defaultConnectTimeoutMs
        val suggested = (ewma * 3.0 + 250.0).toLong()
        return suggested.coerceIn(minConnectTimeoutMs.toLong(), maxConnectTimeoutMs.toLong()).toInt()
    }

    /** Record only a successful TCP connect; later protocol health is tracked separately. */
    @Synchronized
    fun recordConnectSuccess(key: MtProtoEndpointKey, latencyMs: Long): MtProtoEndpointHealthSnapshot {
        require(key.stage == MtProtoEndpointKey.TCP_CONNECT_STAGE)
        require(latencyMs >= 0L)
        val now = nowMs()
        val record = recordFor(key, now)
        val sample = latencyMs.coerceAtLeast(1L).toDouble()
        record.ewmaConnectLatencyMs = record.ewmaConnectLatencyMs?.let { previous ->
            previous + ewmaAlpha * (sample - previous)
        } ?: sample
        record.connectSamples += 1
        record.failures = 0
        record.windowStartedAtMs = Long.MIN_VALUE
        record.cooldownUntilMs = 0L
        record.nextCooldownProbeAtMs = 0L
        record.lastUpdatedAtMs = now
        return snapshot(key, record, now)
    }

    /** Local bind, source-verification, cancellation and handover failures are ignored. */
    @Synchronized
    fun recordFailure(
        key: MtProtoEndpointKey,
        kind: MtProtoEndpointFailureKind,
    ): MtProtoEndpointHealthSnapshot {
        val now = nowMs()
        val record = recordFor(key, now)
        if (key.stage != MtProtoEndpointKey.TCP_CONNECT_STAGE || !kind.countsAgainstEndpoint) {
            record.lastUpdatedAtMs = now
            return snapshot(key, record, now)
        }
        if (record.windowStartedAtMs == Long.MIN_VALUE ||
            now - record.windowStartedAtMs > failureWindowMs
        ) {
            record.failures = 0
            record.windowStartedAtMs = now
            record.cooldownUntilMs = 0L
        }
        record.failures += 1
        if (record.failures >= failureThreshold) {
            record.cooldownUntilMs = now + cooldownMs
            record.nextCooldownProbeAtMs = now + cooldownProbeIntervalMs
        }
        record.lastUpdatedAtMs = now
        return snapshot(key, record, now)
    }

    @Synchronized
    fun snapshot(key: MtProtoEndpointKey): MtProtoEndpointHealthSnapshot {
        val now = nowMs()
        val record = records[key] ?: return MtProtoEndpointHealthSnapshot(
            consecutiveFailures = 0,
            remainingCooldownMs = 0L,
            ewmaConnectLatencyMs = null,
            connectTimeoutMillis = defaultConnectTimeoutMs,
        )
        return snapshot(key, record, now)
    }

    private fun recordFor(key: MtProtoEndpointKey, now: Long): Record {
        val record = records.getOrPut(key) { Record() }
        record.lastUpdatedAtMs = now
        prune(now)
        return record
    }

    private fun snapshot(
        key: MtProtoEndpointKey,
        record: Record,
        now: Long,
    ): MtProtoEndpointHealthSnapshot {
        val ewma = record.ewmaConnectLatencyMs
        val timeout = if (ewma == null || record.connectSamples < MIN_ADAPTIVE_SAMPLES) {
            defaultConnectTimeoutMs
        } else {
            (ewma * 3.0 + 250.0).toLong()
                .coerceIn(minConnectTimeoutMs.toLong(), maxConnectTimeoutMs.toLong()).toInt()
        }
        return MtProtoEndpointHealthSnapshot(
            consecutiveFailures = record.failures,
            remainingCooldownMs = (record.cooldownUntilMs - now).coerceAtLeast(0L),
            ewmaConnectLatencyMs = ewma?.toLong(),
            connectTimeoutMillis = timeout,
        )
    }

    private fun prune(now: Long) {
        val iterator = records.entries.iterator()
        while (iterator.hasNext()) {
            val record = iterator.next().value
            if (now - record.lastUpdatedAtMs > IDLE_RETENTION_MS) iterator.remove()
        }
        while (records.size > maxEntries) {
            val iterator = records.entries.iterator()
            if (!iterator.hasNext()) break
            iterator.next()
            iterator.remove()
        }
    }

    private companion object {
        const val IDLE_RETENTION_MS = 10 * 60_000L
        const val MIN_ADAPTIVE_SAMPLES = 3
    }
}
