package com.kotestrategyz.core

/** Single-flight, bounded MTProto circuit breaker using an injected monotonic clock. */
class MtProtoCircuitBreaker(
    private val nowMs: () -> Long,
    private val initialWaitMs: Long = 1_000L,
    private val maxWaitMs: Long = 30_000L,
    private val minimumHalfOpenIntervalMs: Long = 5_000L,
    private val minimumClosedAttemptIntervalMs: Long = 1_000L,
) {
    enum class State { CLOSED, OPEN, HALF_OPEN }
    data class Decision(val allowed: Boolean, val reason: String? = null, val remainingMs: Long = 0L, val halfOpen: Boolean = false)
    data class Snapshot(val state: State, val failures: Int, val waitMs: Long, val openedAtMs: Long, val halfOpenInFlight: Boolean)

    private var state = State.CLOSED
    private var failures = 0
    private var waitMs = 0L
    private var openedAtMs = 0L
    private var halfOpenInFlight = false
    private var lastAttemptAtMs = Long.MIN_VALUE
    private var lastHalfOpenAttemptAtMs = Long.MIN_VALUE

    init {
        require(initialWaitMs > 0L)
        require(maxWaitMs >= initialWaitMs)
        require(minimumHalfOpenIntervalMs > 0L)
        require(minimumClosedAttemptIntervalMs >= 0L)
    }

    @Synchronized
    fun acquire(): Decision {
        val now = nowMs()
        return when (state) {
            State.CLOSED -> {
                val elapsed = elapsedSince(lastAttemptAtMs, now)
                if (elapsed < minimumClosedAttemptIntervalMs) Decision(false, "cooldown", minimumClosedAttemptIntervalMs - elapsed)
                else {
                    lastAttemptAtMs = now
                    Decision(true)
                }
            }
            State.OPEN -> {
                val remaining = (openedAtMs + waitMs - now).coerceAtLeast(0L)
                if (remaining > 0L) Decision(false, "circuit_open", remaining)
                else {
                    val sinceProbe = elapsedSince(lastHalfOpenAttemptAtMs, now)
                    if (sinceProbe < minimumHalfOpenIntervalMs) Decision(false, "cooldown", minimumHalfOpenIntervalMs - sinceProbe)
                    else {
                        state = State.HALF_OPEN
                        halfOpenInFlight = true
                        lastHalfOpenAttemptAtMs = now
                        lastAttemptAtMs = now
                        Decision(true, halfOpen = true)
                    }
                }
            }
            State.HALF_OPEN -> {
                val sinceProbe = elapsedSince(lastHalfOpenAttemptAtMs, now)
                Decision(false, "circuit_open", (minimumHalfOpenIntervalMs - sinceProbe).coerceAtLeast(1L))
            }
        }
    }

    @Synchronized
    fun onSuccess(): Int {
        val recovered = failures
        state = State.CLOSED
        failures = 0
        waitMs = 0L
        openedAtMs = 0L
        halfOpenInFlight = false
        lastAttemptAtMs = Long.MIN_VALUE
        lastHalfOpenAttemptAtMs = Long.MIN_VALUE
        return recovered
    }

    /** Call only after at least one real upstream network attempt failed. */
    @Synchronized
    fun onFailure(): Snapshot {
        val now = nowMs()
        failures = (failures + 1).coerceAtMost(6)
        waitMs = if (state == State.HALF_OPEN && waitMs > 0L) {
            (waitMs * 2L).coerceAtMost(maxWaitMs)
        } else {
            var next = initialWaitMs
            repeat((failures - 1).coerceAtLeast(0)) { next = (next * 2L).coerceAtMost(maxWaitMs) }
            next
        }
        state = State.OPEN
        openedAtMs = now
        halfOpenInFlight = false
        return snapshot()
    }

    /** A skipped probe is not evidence that the remote DC is unreachable. */
    @Synchronized
    fun onSkipped(): Snapshot {
        if (state == State.HALF_OPEN || halfOpenInFlight) {
            state = State.OPEN
            openedAtMs = nowMs()
            halfOpenInFlight = false
        }
        return snapshot()
    }

    @Synchronized
    fun reset(): Snapshot {
        state = State.CLOSED
        failures = 0
        waitMs = 0L
        openedAtMs = 0L
        halfOpenInFlight = false
        lastAttemptAtMs = Long.MIN_VALUE
        lastHalfOpenAttemptAtMs = Long.MIN_VALUE
        return snapshot()
    }

    @Synchronized
    fun snapshot(): Snapshot = Snapshot(state, failures, waitMs, openedAtMs, halfOpenInFlight)

    private fun elapsedSince(previous: Long, now: Long): Long =
        if (previous == Long.MIN_VALUE) Long.MAX_VALUE else (now - previous).coerceAtLeast(0L)
}
