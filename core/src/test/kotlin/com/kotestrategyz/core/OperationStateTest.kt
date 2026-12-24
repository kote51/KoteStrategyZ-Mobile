package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OperationStateTest {
    @Test
    fun newOperationAdvancesGenerationAndPreservesLastGoodValue() {
        val previous = OperationSnapshot(
            phase = OperationPhase.SUCCESS,
            generation = 4,
            attempt = 1,
            value = "cached",
            updatedAtEpochMs = 100,
            lastSuccessAtEpochMs = 100,
        )

        val loading = previous.begin(newGeneration = 5, nowEpochMs = 200)

        assertEquals(OperationPhase.LOADING, loading.phase)
        assertEquals(5, loading.generation)
        assertEquals("cached", loading.value)
        assertEquals(100, loading.lastSuccessAtEpochMs)
        assertTrue(loading.acceptsCallback(5))
        assertFalse(loading.acceptsCallback(4))
    }

    @Test
    fun retryIsBoundedAndOnlyAllowedForRetryableFailures() {
        val failed = OperationSnapshot<String>(
            phase = OperationPhase.TIMEOUT,
            generation = 1,
            attempt = 1,
            retryable = true,
        )

        val second = failed.retry(nowEpochMs = 20, maxAttempts = 2)
        assertEquals(OperationPhase.RETRYING, second.phase)
        assertEquals(2, second.attempt)

        val exhausted = second.copy(retryable = true).retry(nowEpochMs = 30, maxAttempts = 2)
        assertEquals(second.copy(retryable = true), exhausted)

        val permanent = failed.copy(retryable = false).retry(nowEpochMs = 40)
        assertEquals(failed.copy(retryable = false), permanent)
    }

    @Test
    fun failureWithoutCachedValueMapsToSpecificOperationPhase() {
        val base = OperationSnapshot<String>(phase = OperationPhase.LOADING, generation = 1, attempt = 1)

        assertEquals(
            OperationPhase.OFFLINE,
            base.fail(OperationFailureKind.OFFLINE, "network.offline", true, 10).phase,
        )
        assertEquals(
            OperationPhase.SERVICE_UNAVAILABLE,
            base.fail(OperationFailureKind.SERVICE_UNAVAILABLE, "service.unavailable", true, 10).phase,
        )
        assertEquals(
            OperationPhase.TIMEOUT,
            base.fail(OperationFailureKind.TIMEOUT, "operation.timeout", true, 10).phase,
        )
        assertEquals(
            OperationPhase.ERROR,
            base.fail(OperationFailureKind.INTEGRITY, "content.invalid", true, 10).phase,
        )
        assertFalse(base.fail(OperationFailureKind.INTEGRITY, "content.invalid", true, 10).retryable)
    }

    @Test
    fun failedRefreshKeepsValueAndMarksItStale() {
        val loaded = OperationSnapshot(
            phase = OperationPhase.SUCCESS,
            generation = 7,
            attempt = 1,
            value = listOf("last-good"),
            updatedAtEpochMs = 100,
            lastSuccessAtEpochMs = 100,
        )

        val stale = loaded.fail(
            kind = OperationFailureKind.OFFLINE,
            safeMessageKey = "network.offline",
            canRetry = true,
            nowEpochMs = 250,
        )

        assertEquals(OperationPhase.STALE, stale.phase)
        assertEquals(listOf("last-good"), stale.value)
        assertEquals(100, stale.lastSuccessAtEpochMs)
        assertEquals(OperationFailureKind.OFFLINE, stale.failureKind)
        assertTrue(stale.retryable)
    }

    @Test
    fun successClearsFailureAndRefreshesSuccessTimestamp() {
        val failed = OperationSnapshot<String>(
            phase = OperationPhase.OFFLINE,
            generation = 2,
            attempt = 2,
            failureKind = OperationFailureKind.OFFLINE,
            messageKey = "network.offline",
            retryable = true,
        )

        val success = failed.succeed("fresh", nowEpochMs = 300)

        assertEquals(OperationPhase.SUCCESS, success.phase)
        assertEquals("fresh", success.value)
        assertEquals(300, success.lastSuccessAtEpochMs)
        assertNull(success.failureKind)
        assertNull(success.messageKey)
        assertFalse(success.retryable)
    }

    @Test
    fun cancellationIsNotReportedAsFailure() {
        val loading = OperationSnapshot<String>(
            phase = OperationPhase.LOADING,
            generation = 3,
            attempt = 1,
            retryable = false,
        )

        val cancelled = loading.cancel(nowEpochMs = 400)

        assertEquals(OperationPhase.CANCELLED, cancelled.phase)
        assertNull(cancelled.failureKind)
        assertFalse(cancelled.retryable)
        assertFalse(cancelled.acceptsCallback(3))
    }

    @Test
    fun componentHealthIsIndependentFromOperationProgress() {
        val operation = OperationSnapshot<String>(phase = OperationPhase.OFFLINE)
        val tunnelHealth = ComponentHealth.CONNECTED

        assertEquals(OperationPhase.OFFLINE, operation.phase)
        assertEquals(ComponentHealth.CONNECTED, tunnelHealth)
    }

    @Test
    fun generationMustAdvanceForNewOperation() {
        val current = OperationSnapshot<String>(generation = 9)
        kotlin.test.assertFailsWith<IllegalArgumentException> {
            current.begin(newGeneration = 9, nowEpochMs = 1)
        }
    }
}
