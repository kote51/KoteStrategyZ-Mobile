package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class NetworkProfilePolicyTest {
    private val default = NetworkProfile("balanced", IpFamilyMode.AUTO)
    private val wifi = NetworkProfile("wifi-fast", IpFamilyMode.AUTO_FAILOVER)
    private val cellular = NetworkProfile("mobile-safe", IpFamilyMode.IPV4_ONLY)

    @Test
    fun `selects a dedicated profile for each network kind`() {
        val profiles = mapOf(
            NetworkKind.WIFI to wifi,
            NetworkKind.CELLULAR to cellular,
        )
        assertEquals(wifi, NetworkProfileSelector.select(NetworkKind.WIFI, profiles, default).profile)
        assertEquals(cellular, NetworkProfileSelector.select(NetworkKind.CELLULAR, profiles, default).profile)
        assertEquals(default, NetworkProfileSelector.select(NetworkKind.ETHERNET, profiles, default).profile)
    }

    @Test
    fun `requires rebind when active network identity changes`() {
        val decision = NetworkProfileSelector.select(
            NetworkKind.WIFI, mapOf(NetworkKind.WIFI to wifi), default,
            previousNetworkIdentity = "wifi-a",
            currentNetworkIdentity = "wifi-b",
            previousProfile = wifi,
        )
        assertTrue(decision.reconnectRequired)
        assertEquals("Active network changed", decision.reason)
    }

    @Test
    fun `does not reconnect when network and selected profile are unchanged`() {
        val decision = NetworkProfileSelector.select(
            NetworkKind.CELLULAR, mapOf(NetworkKind.CELLULAR to cellular), default,
            previousNetworkIdentity = "cell-1",
            currentNetworkIdentity = "cell-1",
            previousProfile = cellular,
        )
        assertFalse(decision.reconnectRequired)
        assertEquals("Network and profile unchanged", decision.reason)
    }

    @Test
    fun `profile change requires reconnect even on same network`() {
        val decision = NetworkProfileSelector.select(
            NetworkKind.WIFI, mapOf(NetworkKind.WIFI to wifi), default,
            previousNetworkIdentity = "wifi-a",
            currentNetworkIdentity = "wifi-a",
            previousProfile = default,
        )
        assertTrue(decision.reconnectRequired)
    }

    @Test
    fun `disabled network profile falls back to enabled default`() {
        val disabledWifi = wifi.copy(enabled = false)
        val decision = NetworkProfileSelector.select(
            NetworkKind.WIFI,
            mapOf(NetworkKind.WIFI to disabledWifi),
            default,
            previousNetworkIdentity = "wifi-a",
            currentNetworkIdentity = "wifi-a",
            previousProfile = disabledWifi,
        )
        assertEquals(default, decision.profile)
        assertTrue(decision.usedDefaultProfile)
        assertTrue(decision.reconnectRequired)
        assertEquals("Network profile disabled; default profile selected", decision.reason)
    }

    @Test
    fun `disabled default profile is rejected instead of silently selected`() {
        assertFailsWith<IllegalArgumentException> {
            NetworkProfileSelector.select(
                NetworkKind.ETHERNET,
                emptyMap(),
                default.copy(enabled = false),
            )
        }
    }
}
