package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TelegramTransportPolicyTest {
    @Test
    fun returnsOnlyConfiguredAndNonCoolingTransportsInStableOrder() {
        assertEquals(
            listOf(TelegramTransportId.NATIVE_TCP, TelegramTransportId.MTPROXY),
            TelegramTransportPolicy.orderedCandidates(
                configured = setOf(
                    TelegramTransportId.NATIVE_TCP,
                    TelegramTransportId.WSS,
                    TelegramTransportId.MTPROXY,
                ),
                coolingDown = setOf(TelegramTransportId.WSS),
            ),
        )
    }

    @Test
    fun prefersWssBeforeNativeTcpWhenNoTransportHasBeenProvenYet() {
        assertEquals(
            listOf(TelegramTransportId.WSS, TelegramTransportId.NATIVE_TCP, TelegramTransportId.MTPROXY),
            TelegramTransportPolicy.orderedCandidates(configured = TelegramTransportId.entries.toSet()),
        )
    }

    @Test
    fun prefersLastKnownGoodWithoutDuplicatingIt() {
        assertEquals(
            listOf(TelegramTransportId.WSS, TelegramTransportId.NATIVE_TCP, TelegramTransportId.MTPROXY),
            TelegramTransportPolicy.orderedCandidates(
                configured = TelegramTransportId.entries.toSet(),
                lastKnownGood = TelegramTransportId.WSS,
            ),
        )
    }

    @Test
    fun returnsNoCandidatesWhenNothingIsConfiguredOrEverythingIsCoolingDown() {
        assertTrue(TelegramTransportPolicy.orderedCandidates(emptySet()).isEmpty())
        assertTrue(
            TelegramTransportPolicy.orderedCandidates(
                configured = TelegramTransportId.entries.toSet(),
                coolingDown = TelegramTransportId.entries.toSet(),
            ).isEmpty(),
        )
    }

    @Test
    fun tcpConnectAndWebSocketUpgradeAreNotEndToEndHealth() {
        val tcpConnected = TelegramTransportAttempt(
            TelegramTransportId.NATIVE_TCP,
            TelegramTransportStage.TCP_CONNECTED,
            TelegramTransportOutcome.CONNECTED,
        )
        val wsUpgraded = TelegramTransportAttempt(
            TelegramTransportId.WSS,
            TelegramTransportStage.WEBSOCKET_UPGRADE,
            TelegramTransportOutcome.CONNECTED,
        )
        val telegramResponse = TelegramTransportAttempt(
            TelegramTransportId.NATIVE_TCP,
            TelegramTransportStage.MTProto_RESPONSE,
            TelegramTransportOutcome.HEALTHY,
        )

        assertFalse(TelegramTransportPolicy.isEndToEndHealthy(tcpConnected))
        assertFalse(TelegramTransportPolicy.isEndToEndHealthy(wsUpgraded))
        assertTrue(TelegramTransportPolicy.isEndToEndHealthy(telegramResponse))
    }
}
