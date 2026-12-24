package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MtProtoDirectNetworkSelectionPolicyTest {
    private class FakeConnectivityManager(var activeHandle: Long? = null) {
        val networks = mutableListOf<MtProtoDirectNetworkCandidate>()
        fun choose(preferred: Long? = null): MtProtoDirectNetworkCandidate? =
            MtProtoDirectNetworkSelectionPolicy.select(
                networks.map { it.copy(active = it.networkHandle == activeHandle) },
                preferred,
            )
    }

    private class VirtualClock(var nowMs: Long = 0L) {
        fun advanceBy(deltaMs: Long) { nowMs += deltaMs }
    }

    private fun wifi(handle: Long, validated: Boolean = true) =
        MtProtoDirectNetworkCandidate(handle, MtProtoPhysicalTransport.WIFI, validated, vpn = false, active = false)

    private fun cell(handle: Long, validated: Boolean = true) =
        MtProtoDirectNetworkCandidate(handle, MtProtoPhysicalTransport.CELLULAR, validated, vpn = false, active = false)

    @Test
    fun boundWifiSurvivesCellCapabilitiesChangeWithoutRestart() {
        val manager = FakeConnectivityManager(activeHandle = 22L)
        manager.networks += wifi(11L)
        manager.networks += cell(22L)
        assertEquals(11L, manager.choose(preferred = 11L)?.networkHandle)
        assertTrue(MtProtoDirectNetworkSelectionPolicy.shouldRetainBinding(
            boundNetworkHandle = 11L,
            candidates = manager.networks,
            invalidSinceMs = null,
            nowMs = 50_000L,
        ))
    }

    @Test
    fun lostWifiHandsOverToValidatedCellWithoutAmbiguity() {
        val manager = FakeConnectivityManager()
        manager.networks += cell(22L)
        assertEquals(22L, manager.choose(preferred = 11L)?.networkHandle)
    }

    @Test
    fun noNetworksKeepsBindingOnlyForThreeSecondGrace() {
        val clock = VirtualClock()
        val manager = FakeConnectivityManager()
        assertEquals(null, manager.choose(preferred = 11L))
        assertTrue(MtProtoDirectNetworkSelectionPolicy.shouldRetainBinding(
            boundNetworkHandle = 11L,
            candidates = manager.networks,
            invalidSinceMs = clock.nowMs,
            nowMs = clock.nowMs,
        ))
        clock.advanceBy(2_999L)
        assertTrue(MtProtoDirectNetworkSelectionPolicy.shouldRetainBinding(
            11L, manager.networks, invalidSinceMs = 0L, nowMs = clock.nowMs,
        ))
        clock.advanceBy(1L)
        assertFalse(MtProtoDirectNetworkSelectionPolicy.shouldRetainBinding(
            11L, manager.networks, invalidSinceMs = 0L, nowMs = clock.nowMs,
        ))
    }

    @Test
    fun simultaneousNetworksUseWifiBeforeCellularWhenNoPhysicalDefaultExists() {
        val manager = FakeConnectivityManager()
        manager.networks += cell(22L)
        manager.networks += wifi(11L)
        assertEquals(11L, manager.choose()?.networkHandle)
    }

    @Test
    fun activePhysicalNetworkOutranksTransportPreference() {
        val manager = FakeConnectivityManager(activeHandle = 22L)
        manager.networks += wifi(11L)
        manager.networks += cell(22L)
        assertEquals(22L, manager.choose()?.networkHandle)
    }

    @Test
    fun vpnAndUnvalidatedNetworksAreNeverSelected() {
        val manager = FakeConnectivityManager()
        manager.networks += wifi(11L, validated = false)
        manager.networks += MtProtoDirectNetworkCandidate(
            33L, MtProtoPhysicalTransport.WIFI, validated = true, vpn = true, active = false,
        )
        assertEquals(null, manager.choose())
    }
}
