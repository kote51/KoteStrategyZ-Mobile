package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NetworkProfilePolicyTest {
    private val default = NetworkProfile("bbdpi-v013-1", IpFamilyMode.AUTO)
    private val wifi = NetworkProfile("bbdpi-v013-2", IpFamilyMode.AUTO_FAILOVER)
    private val cellular = NetworkProfile("bbdpi-v013-3", IpFamilyMode.IPV4_ONLY)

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
    fun `disabled network profile falls back to default`() {
        val disabledWifi = wifi.copy(enabled = false)
        val decision = NetworkProfileSelector.select(
            NetworkKind.WIFI, mapOf(NetworkKind.WIFI to disabledWifi), default,
        )
        assertEquals(default, decision.profile)
        assertEquals("Network profile disabled; using default", decision.reason)
        assertTrue(decision.reconnectRequired)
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
    fun `unknown network identity does not cause repeated reconnect requests`() {
        val decision = NetworkProfileSelector.select(
            NetworkKind.CELLULAR,
            mapOf(NetworkKind.CELLULAR to cellular),
            default,
            previousNetworkIdentity = null,
            currentNetworkIdentity = null,
            previousProfile = cellular,
            previousNetworkKind = NetworkKind.CELLULAR,
        )
        assertFalse(decision.reconnectRequired)
        assertEquals("Network and profile unchanged", decision.reason)
    }

    @Test
    fun `network kind change requires reconnect even when identities are unavailable`() {
        val decision = NetworkProfileSelector.select(
            NetworkKind.CELLULAR,
            mapOf(NetworkKind.CELLULAR to cellular),
            default,
            previousNetworkIdentity = null,
            currentNetworkIdentity = null,
            previousProfile = wifi,
            previousNetworkKind = NetworkKind.WIFI,
        )
        assertTrue(decision.reconnectRequired)
        assertEquals("Network kind and profile changed", decision.reason)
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
    fun `first observation requests exactly one initial selection`() {
        val first = NetworkProfileSelector.select(
            NetworkKind.WIFI,
            mapOf(NetworkKind.WIFI to wifi),
            default,
            previousNetworkIdentity = null,
            currentNetworkIdentity = null,
            previousProfile = null,
            previousNetworkKind = null,
        )
        assertTrue(first.reconnectRequired)
        assertEquals("Initial network profile selection", first.reason)

        val repeated = NetworkProfileSelector.select(
            NetworkKind.WIFI,
            mapOf(NetworkKind.WIFI to wifi),
            default,
            previousNetworkIdentity = null,
            currentNetworkIdentity = null,
            previousProfile = first.profile,
            previousNetworkKind = NetworkKind.WIFI,
        )
        assertFalse(repeated.reconnectRequired)
        assertEquals("Network and profile unchanged", repeated.reason)
    }

    @Test
    fun `partial identity information is not treated as proof of network change`() {
        val decision = NetworkProfileSelector.select(
            NetworkKind.WIFI,
            mapOf(NetworkKind.WIFI to wifi),
            default,
            previousNetworkIdentity = "wifi-a",
            currentNetworkIdentity = null,
            previousProfile = wifi,
            previousNetworkKind = NetworkKind.WIFI,
        )
        assertFalse(decision.reconnectRequired)
    }

    @Test
    fun `transport change requires rebind even when selected profile is identical`() {
        val decision = NetworkProfileSelector.select(
            NetworkKind.CELLULAR,
            mapOf(NetworkKind.CELLULAR to wifi),
            default,
            previousNetworkIdentity = null,
            currentNetworkIdentity = null,
            previousProfile = wifi,
            previousNetworkKind = NetworkKind.WIFI,
        )
        assertTrue(decision.reconnectRequired)
        assertEquals("Network kind changed", decision.reason)
    }

    @Test
    fun `same identity with a newly selected profile requests one rebind`() {
        val decision = NetworkProfileSelector.select(
            NetworkKind.WIFI,
            mapOf(NetworkKind.WIFI to wifi.copy(ipFamilyMode = IpFamilyMode.IPV4_ONLY)),
            default,
            previousNetworkIdentity = "wifi-a",
            currentNetworkIdentity = "wifi-a",
            previousProfile = wifi,
            previousNetworkKind = NetworkKind.WIFI,
        )
        assertTrue(decision.reconnectRequired)
        assertEquals("Network profile changed", decision.reason)
    }

}
