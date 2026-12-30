package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class MtProtoCircuitBreakerTest {
    private class VirtualClock(var now: Long = 0L) {
        fun advance(ms: Long) { now += ms }
    }

    private fun openAfterSixFailures(clock: VirtualClock): MtProtoCircuitBreaker {
        val breaker = MtProtoCircuitBreaker(nowMs = { clock.now })
        repeat(6) { index ->
            assertTrue(breaker.acquire().allowed, "failure cycle $index should be admitted")
            breaker.onFailure()
            if (index < 5) clock.advance(maxOf(breaker.snapshot().waitMs, 5_000L))
        }
        assertEquals(6, breaker.snapshot().failures)
        assertEquals(30_000L, breaker.snapshot().waitMs)
        return breaker
    }

    @Test
    fun sixFailuresDoNotProbeAt29SecondsButAllowExactlyOneAt31Seconds() {
        val clock = VirtualClock()
        val breaker = openAfterSixFailures(clock)
        clock.advance(29_000L)
        assertEquals("circuit_open", breaker.acquire().reason)
        clock.advance(2_000L)
        assertTrue(breaker.acquire().let { it.allowed && it.halfOpen })
        assertFalse(breaker.acquire().allowed)
        assertEquals(MtProtoCircuitBreaker.State.HALF_OPEN, breaker.snapshot().state)
    }

    @Test
    fun successClosesCircuitAndResetsAllFailureCounters() {
        val clock = VirtualClock()
        val breaker = openAfterSixFailures(clock)
        clock.advance(31_000L)
        assertTrue(breaker.acquire().halfOpen)
        assertEquals(6, breaker.onSuccess())
        assertEquals(MtProtoCircuitBreaker.State.CLOSED, breaker.snapshot().state)
        assertEquals(0, breaker.snapshot().failures)
        assertEquals(0L, breaker.snapshot().waitMs)
        assertTrue(breaker.acquire().allowed)
    }

    @Test
    fun resetAfterAwgHandoverClearsCircuitAndAllowsImmediateAttempt() {
        val clock = VirtualClock()
        val breaker = openAfterSixFailures(clock)
        breaker.reset()
        assertEquals(MtProtoCircuitBreaker.State.CLOSED, breaker.snapshot().state)
        assertEquals(0, breaker.snapshot().failures)
        assertEquals(0L, breaker.snapshot().waitMs)
        assertTrue(breaker.acquire().allowed)
    }

    @Test
    fun skippedBecauseThereAreNoCandidatesDoesNotMarkDcUnreachable() {
        val clock = VirtualClock()
        val breaker = MtProtoCircuitBreaker(nowMs = { clock.now })
        assertTrue(breaker.acquire().allowed)
        breaker.onSkipped()
        assertEquals(MtProtoCircuitBreaker.State.CLOSED, breaker.snapshot().state)
        assertEquals(0, breaker.snapshot().failures)
        assertEquals(0L, breaker.snapshot().waitMs)
    }

    @Test
    fun skippedHalfOpenProbeReturnsToOpenWithoutAddingAFailure() {
        val clock = VirtualClock()
        val breaker = MtProtoCircuitBreaker(nowMs = { clock.now })
        assertTrue(breaker.acquire().allowed)
        val firstFailure = breaker.onFailure()
        clock.advance(firstFailure.waitMs)
        assertTrue(breaker.acquire().halfOpen)

        val skipped = breaker.onSkipped()
        assertEquals(MtProtoCircuitBreaker.State.OPEN, skipped.state)
        assertEquals(1, skipped.failures)
        assertEquals(firstFailure.waitMs, skipped.waitMs)
        assertFalse(skipped.halfOpenInFlight)

        clock.advance(maxOf(skipped.waitMs, 5_000L))
        assertTrue(breaker.acquire().halfOpen)
    }

    @Test
    fun onlyOneHalfOpenProbeIsAllowedAndFailedProbeReopensCircuit() {
        val clock = VirtualClock()
        val breaker = MtProtoCircuitBreaker(nowMs = { clock.now })
        assertTrue(breaker.acquire().allowed)
        breaker.onFailure()
        clock.advance(1_000L)
        assertTrue(breaker.acquire().halfOpen)
        assertFalse(breaker.acquire().allowed)
        val reopened = breaker.onFailure()
        assertEquals(MtProtoCircuitBreaker.State.OPEN, reopened.state)
        assertEquals(2_000L, reopened.waitMs)
        clock.advance(5_000L)
        assertTrue(breaker.acquire().halfOpen)
    }
    // ADR-0011: a half-open circuit admits one recovery probe even under concurrent selection.
    @Test
    fun concurrentHalfOpenAdmissionAllowsExactlyOneProbe() {
        val clock = VirtualClock()
        val breaker = MtProtoCircuitBreaker(nowMs = { clock.now })
        assertTrue(breaker.acquire().allowed)
        val opened = breaker.onFailure()
        clock.advance(opened.waitMs)

        val workers = 24
        val ready = CountDownLatch(workers)
        val start = CountDownLatch(1)
        val done = CountDownLatch(workers)
        val admitted = AtomicInteger(0)
        repeat(workers) {
            Thread {
                ready.countDown()
                try {
                    start.await()
                    if (breaker.acquire().let { it.allowed && it.halfOpen }) {
                        admitted.incrementAndGet()
                    }
                } finally {
                    done.countDown()
                }
            }.start()
        }

        assertTrue(ready.await(5, TimeUnit.SECONDS), "all workers should be ready")
        start.countDown()
        assertTrue(done.await(5, TimeUnit.SECONDS), "all workers should finish")
        assertEquals(1, admitted.get())
        assertEquals(MtProtoCircuitBreaker.State.HALF_OPEN, breaker.snapshot().state)
        assertTrue(breaker.snapshot().halfOpenInFlight)
    }

}
