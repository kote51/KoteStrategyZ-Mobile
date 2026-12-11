package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertNotNull

class DnsResolverHealthControllerTest {
    @Test
    fun requiresConfirmedFailuresBeforeFailover() {
        val controller = DnsResolverHealthController()
        val first = controller.select(0)
        assertEquals("cloudflare", first?.provider?.id)
        controller.recordProbe("cloudflare", true, 30, 10)
        assertEquals("cloudflare", controller.select(20)?.provider?.id)

        controller.recordProbe("cloudflare", false, null, 30, "TIMEOUT")
        assertEquals("cloudflare", controller.select(40)?.provider?.id)
        controller.recordProbe("cloudflare", false, null, 50, "TIMEOUT")
        assertEquals("google", controller.select(60)?.provider?.id)
    }

    @Test
    fun unhealthyProviderIsRetriedOnlyAfterCooldownAndNeedsRecoverySamples() {
        val controller = DnsResolverHealthController(
            failuresBeforeUnhealthy = 2,
            successesBeforeRecovery = 2,
            baseBackoffMillis = 1_000,
            maxBackoffMillis = 4_000,
        )
        controller.recordProbe("cloudflare", false, null, 0)
        val failed = controller.recordProbe("cloudflare", false, null, 10)
        assertEquals(1_010L, failed.retryAfterMillis)
        assertEquals("google", controller.select(100)?.provider?.id)

        listOf("google", "quad9", "adguard").forEach { provider ->
            controller.recordProbe(provider, false, null, 20)
            controller.recordProbe(provider, false, null, 30)
        }
        assertNull(controller.select(1_009))

        val retry = controller.select(1_010)
        assertEquals("cloudflare", retry?.provider?.id)
        assertEquals("COOLDOWN_EXPIRED_RETRY", retry?.reason)
        assertEquals(ResolverHealthStatus.UNHEALTHY, retry?.health?.status)

        val firstRecovery = controller.recordProbe("cloudflare", true, 25, 1_020)
        assertEquals(ResolverHealthStatus.UNHEALTHY, firstRecovery.status)
        val recovered = controller.recordProbe("cloudflare", true, 20, 1_030)
        assertEquals(ResolverHealthStatus.HEALTHY, recovered.status)
        assertEquals("cloudflare", controller.select(1_040)?.provider?.id)
    }

    @Test
    fun successfulBackupProbeDoesNotDisplaceHealthyActiveResolver() {
        val controller = DnsResolverHealthController()
        controller.select(0)
        controller.recordProbe("cloudflare", true, 30, 10)
        controller.recordProbe("google", true, 5, 20)
        assertEquals("cloudflare", controller.activeProviderId())
        assertEquals("cloudflare", controller.select(30)?.provider?.id)
    }

    @Test
    fun manualPinNeverFallsThroughToAnotherResolver() {
        val controller = DnsResolverHealthController()
        controller.recordProbe("quad9", false, null, 0)
        controller.recordProbe("quad9", false, null, 10)
        assertNull(controller.select(100, pinnedProviderId = "quad9"))
        assertEquals("quad9", controller.select(1_010, pinnedProviderId = "quad9")?.provider?.id)
        assertNotNull(controller.select(0, pinnedProviderId = "adguard"))
    }

    @Test
    fun networkResetReturnsAllResolversToUnknown() {
        val controller = DnsResolverHealthController()
        controller.recordProbe("cloudflare", true, 10, 0)
        controller.resetNetworkState()
        assertEquals(null, controller.activeProviderId())
        assertEquals(ResolverHealthStatus.UNKNOWN, controller.snapshot().first().status)
    }
}
