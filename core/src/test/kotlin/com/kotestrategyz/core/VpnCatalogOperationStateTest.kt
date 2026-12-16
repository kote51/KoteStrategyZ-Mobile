package com.kotestrategyz.core

import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VpnCatalogOperationStateTest {
    private val source = VpnCatalogSource(
        id = "test",
        name = "Test",
        manifestUrl = "https://example.org/index.json",
        maintainer = "KSZ",
        license = "MIT",
    )

    @Test
    fun successfulRefreshPublishesValidatedEntriesAsSuccess() {
        val manifest = """{"schemaVersion":1,"entries":[]}"""
        val result = VpnCatalogRepository { _, _ -> manifest.toByteArray() }.load(source)
        val state = result.toOperationSnapshot(
            previous = OperationSnapshot(generation = 1),
            generation = 2,
            nowEpochMs = 100,
        )

        assertEquals(OperationPhase.SUCCESS, state.phase)
        assertTrue(state.value!!.isEmpty())
        assertEquals(100, state.lastSuccessAtEpochMs)
        assertNull(state.failureKind)
    }

    @Test
    fun timeoutIsRetryableAndDoesNotExposeRawExceptionInUiState() {
        val result = VpnCatalogRepository { _, _ -> throw SocketTimeoutException("private host detail") }
            .load(source)
        val state = result.toOperationSnapshot(
            previous = OperationSnapshot(generation = 4),
            generation = 5,
            nowEpochMs = 200,
        )

        assertEquals(OperationPhase.TIMEOUT, state.phase)
        assertEquals(OperationFailureKind.TIMEOUT, state.failureKind)
        assertEquals("catalog.request_timeout", state.messageKey)
        assertTrue(state.retryable)
        assertTrue(state.messageKey!!.none { it == ':' })
    }

    @Test
    fun offlineRefreshRetainsLastGoodCatalogAsStale() {
        val previous = OperationSnapshot(
            phase = OperationPhase.SUCCESS,
            generation = 7,
            attempt = 1,
            value = emptyList<VpnCatalogEntry>(),
            updatedAtEpochMs = 100,
            lastSuccessAtEpochMs = 100,
        )
        val result = VpnCatalogRepository { _, _ -> throw UnknownHostException("private hostname") }
            .load(source)
        val state = result.toOperationSnapshot(previous, generation = 8, nowEpochMs = 300)

        assertEquals(OperationPhase.STALE, state.phase)
        assertEquals(OperationFailureKind.OFFLINE, state.failureKind)
        assertEquals("catalog.network_offline", state.messageKey)
        assertTrue(state.retryable)
        assertTrue(state.value!!.isEmpty())
        assertEquals(100, state.lastSuccessAtEpochMs)
    }
}
