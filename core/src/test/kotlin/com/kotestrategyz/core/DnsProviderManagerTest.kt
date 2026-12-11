package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertNotNull

class DnsProviderManagerTest {
    @Test
    fun autoModeSelectsProviderAndUsesSuccessLatency() {
        val manager = DnsProviderManager()
        val first = manager.select(0)
        assertNotNull(first)
        assertEquals("cloudflare", first.provider.id)
        manager.reportSuccess(first.provider.id, 42, 100)
        assertEquals("cloudflare", manager.activeProviderId())
        assertEquals(42L, manager.snapshot().first { it.providerId == "cloudflare" }.latencyEwmaMillis)
        val stable = manager.select(200)
        assertEquals("cloudflare", stable?.provider?.id)
        assertEquals("ACTIVE_PROVIDER", stable?.reason)
    }

    @Test
    fun failedProviderIsSkippedUntilBackoffExpires() {
        val manager = DnsProviderManager(baseBackoffMillis = 1_000, maxBackoffMillis = 4_000)
        manager.reportFailure("cloudflare", 100)
        val fallback = manager.select(100)
        assertNotNull(fallback)
        assertEquals("google", fallback.provider.id)
        assertNull(manager.select(1_099)?.takeIf { it.provider.id == "cloudflare" })
        manager.reportFailure("google", 100)
        manager.reportFailure("quad9", 100)
        manager.reportFailure("adguard", 100)
        manager.reportFailure("mullvad", 100)
        assertNull(manager.select(1_099))
        assertEquals("cloudflare", manager.select(1_100)?.provider?.id)
    }

    @Test
    fun manualPinDoesNotSilentlyFailOver() {
        val manager = DnsProviderManager()
        manager.configure(DnsSelectionMode.MANUAL, "quad9")
        assertEquals("quad9", manager.select(0)?.provider?.id)
        manager.reportFailure("quad9", 0)
        assertNull(manager.select(500))
        assertEquals("quad9", manager.select(1_000)?.provider?.id)
    }

    @Test
    fun unknownProviderCannotBePinned() {
        val manager = DnsProviderManager()
        val error = runCatching { manager.configure(DnsSelectionMode.MANUAL, "not-a-provider") }.exceptionOrNull()
        assertEquals("DNS_PROVIDER_UNKNOWN", error?.message)
    }
}
