package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConnectionRecoveryPolicyTest {
    private val policy = ConnectionRecoveryPolicy(
        baseDelayMs = 1_000,
        maxDelayMs = 4_000,
        maxRetries = 3,
        stableResetAfterMs = 10_000,
    )

    @Test fun usesBoundedExponentialBackoff() {
        var state = RecoveryState()
        val expected = listOf(1_000L, 2_000L, 4_000L)
        expected.forEachIndexed { index, delay ->
            val decision = policy.onFailure(state, 10_000L + index * 10_000L)
            assertEquals(RecoveryAction.RETRY_CONNECTION, decision.action)
            assertEquals(delay, decision.delayMs)
            state = decision.state
        }
    }

    @Test fun retryIsNotDueBeforeDeadline() {
        val state = policy.onFailure(RecoveryState(), 5_000).state
        assertFalse(policy.isRetryDue(state, 5_999))
        assertTrue(policy.isRetryDue(state, 6_000))
    }

    @Test fun retryLimitEntersSafeModeInsteadOfLoopingForever() {
        var state = RecoveryState()
        repeat(3) { state = policy.onFailure(state, it * 10_000L).state }
        val decision = policy.onFailure(state, 40_000)
        assertEquals(RecoveryAction.ENTER_SAFE_MODE, decision.action)
        assertTrue(decision.state.safeMode)
        assertNull(decision.state.nextAttemptAtMs)
    }

    @Test fun healthyConnectionResetsOnlyAfterStabilityWindow() {
        var state = policy.onFailure(RecoveryState(), 1_000).state
        state = policy.onProbeSuccess(state, 2_000).state
        assertEquals(1, state.consecutiveFailures)
        state = policy.onProbeSuccess(state, 12_000).state
        assertEquals(0, state.consecutiveFailures)
    }

    @Test fun retryDeadlineIsIndependentOfWallClockEpoch() {
        val state = policy.onFailure(RecoveryState(), 12_345L).state
        assertEquals(13_345L, state.nextAttemptAtMs)
        assertFalse(policy.isRetryDue(state, 13_344L))
        assertTrue(policy.isRetryDue(state, 13_345L))
    }

    @Test fun safeModeDoesNotAutomaticallyRestartRetryLoop() {
        var state = RecoveryState()
        repeat(3) { state = policy.onFailure(state, it * 10_000L).state }
        state = policy.onFailure(state, 40_000).state
        val decision = policy.onProbeSuccess(state, 100_000)
        assertEquals(RecoveryAction.KEEP_CONNECTION, decision.action)
        assertTrue(decision.state.safeMode)
    }
}
