package com.kotestrategyz.core

/** Result of the bounded reconnect policy; the Android service performs the action. */
enum class RecoveryAction { RETRY_CONNECTION, ENTER_SAFE_MODE, KEEP_CONNECTION }

data class RecoveryState(
    val consecutiveFailures: Int = 0,
    val nextAttemptAtEpochMs: Long? = null,
    val healthySinceEpochMs: Long? = null,
    val safeMode: Boolean = false,
) {
    init {
        require(consecutiveFailures >= 0)
    }
}

data class RecoveryDecision(
    val state: RecoveryState,
    val action: RecoveryAction,
    val delayMs: Long,
    val reason: String,
)

/**
 * Pure bounded-backoff policy. It never schedules work itself and never changes
 * VPN/APN settings. The Android adapter owns actual reconnects and probes.
 */
class ConnectionRecoveryPolicy(
    private val baseDelayMs: Long = 1_000,
    private val maxDelayMs: Long = 30_000,
    private val maxRetries: Int = 5,
    private val stableResetAfterMs: Long = 60_000,
) {
    init {
        require(baseDelayMs > 0)
        require(maxDelayMs >= baseDelayMs)
        require(maxRetries > 0)
        require(stableResetAfterMs > 0)
    }

    fun onFailure(previous: RecoveryState, nowEpochMs: Long): RecoveryDecision {
        if (previous.safeMode || previous.consecutiveFailures >= maxRetries) {
            val safe = previous.copy(safeMode = true, nextAttemptAtEpochMs = null)
            return RecoveryDecision(safe, RecoveryAction.ENTER_SAFE_MODE, 0,
                "Retry limit reached; stop reconnect loop and keep safe networking")
        }

        val failures = previous.consecutiveFailures + 1
        val exponent = (failures - 1).coerceAtMost(30)
        val multiplier = 1L shl exponent
        val delay = if (baseDelayMs > maxDelayMs / multiplier) maxDelayMs
                    else (baseDelayMs * multiplier).coerceAtMost(maxDelayMs)
        val nextAt = if (nowEpochMs > Long.MAX_VALUE - delay) Long.MAX_VALUE else nowEpochMs + delay
        val next = RecoveryState(failures, nextAt, null, false)
        return RecoveryDecision(next, RecoveryAction.RETRY_CONNECTION, delay,
            "Bounded exponential backoff after connection failure")
    }

    /** Keep failure history until the connection has remained healthy long enough. */
    fun onProbeSuccess(previous: RecoveryState, nowEpochMs: Long): RecoveryDecision {
        if (previous.safeMode) {
            return RecoveryDecision(previous, RecoveryAction.KEEP_CONNECTION, 0,
                "Safe mode requires an explicit user or adapter recovery")
        }
        val healthySince = previous.healthySinceEpochMs ?: nowEpochMs
        val stableFor = (nowEpochMs - healthySince).coerceAtLeast(0)
        val next = if (stableFor >= stableResetAfterMs) {
            RecoveryState()
        } else {
            previous.copy(nextAttemptAtEpochMs = null, healthySinceEpochMs = healthySince)
        }
        return RecoveryDecision(next, RecoveryAction.KEEP_CONNECTION, 0,
            if (next.consecutiveFailures == 0) "Connection stable; retry counter reset"
            else "Connection probe passed; waiting for stability window")
    }

    fun isRetryDue(state: RecoveryState, nowEpochMs: Long): Boolean =
        !state.safeMode && state.nextAttemptAtEpochMs?.let { nowEpochMs >= it } == true
}
