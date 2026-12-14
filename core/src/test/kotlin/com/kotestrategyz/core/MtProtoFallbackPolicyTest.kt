package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MtProtoFallbackPolicyTest {
    @Test
    fun awgModeFailsClosedWhenTunnelIsNotReady() {
        assertTrue(MtProtoFallbackPolicy.orderedRoutes(
            MtProtoFallbackAvailability(
                mode = MtProtoNetworkMode.AMNEZIAWG,
                physicalNetworkValidated = true,
                awgTunnelReady = false,
                workerConfigured = true,
                cloudflareProxyConfigured = true,
            )
        ).isEmpty())
    }

    @Test
    fun awgModeOffersOnlyConfiguredWebSocketFallbacksByDefault() {
        assertEquals(
            listOf(
                MtProtoFallbackRoute.DIRECT_WSS,
                MtProtoFallbackRoute.CLOUDFLARE_WORKER_WSS,
                MtProtoFallbackRoute.CLOUDFLARE_PROXY_WSS,
            ),
            MtProtoFallbackPolicy.orderedRoutes(
                MtProtoFallbackAvailability(
                    mode = MtProtoNetworkMode.AMNEZIAWG,
                    physicalNetworkValidated = false,
                    awgTunnelReady = true,
                    workerConfigured = true,
                    cloudflareProxyConfigured = true,
                )
            ),
        )
    }

    @Test
    fun noAwgModeRequiresValidatedAndExplicitlyBoundPhysicalNetwork() {
        val missingBinding = MtProtoFallbackAvailability(
            mode = MtProtoNetworkMode.PHYSICAL_NETWORK,
            physicalNetworkValidated = true,
            awgTunnelReady = false,
            workerConfigured = true,
            cloudflareProxyConfigured = true,
        )
        assertTrue(MtProtoFallbackPolicy.orderedRoutes(missingBinding).isEmpty())

        val verified = missingBinding.copy(physicalNetworkBindingVerified = true)
        assertEquals(
            listOf(
                MtProtoFallbackRoute.DIRECT_WSS,
                MtProtoFallbackRoute.CLOUDFLARE_WORKER_WSS,
                MtProtoFallbackRoute.CLOUDFLARE_PROXY_WSS,
            ),
            MtProtoFallbackPolicy.orderedRoutes(verified),
        )
    }

    @Test
    fun unvalidatedPhysicalNetworkNeverGetsFallbackEvenWhenBindingFlagIsSet() {
        val availability = MtProtoFallbackAvailability(
            mode = MtProtoNetworkMode.PHYSICAL_NETWORK,
            physicalNetworkValidated = false,
            awgTunnelReady = false,
            physicalNetworkBindingVerified = true,
            workerConfigured = true,
            cloudflareProxyConfigured = true,
            allowDirectTcp = true,
        )
        assertFalse(MtProtoFallbackPolicy.canAttempt(availability, MtProtoFallbackRoute.DIRECT_WSS))
        assertTrue(MtProtoFallbackPolicy.orderedRoutes(availability).isEmpty())
    }

    @Test
    fun directTcpIsNeverEnabledImplicitly() {
        val availability = MtProtoFallbackAvailability(
            mode = MtProtoNetworkMode.PHYSICAL_NETWORK,
            physicalNetworkValidated = true,
            awgTunnelReady = false,
            physicalNetworkBindingVerified = true,
        )
        assertFalse(MtProtoFallbackPolicy.canAttempt(availability, MtProtoFallbackRoute.DIRECT_TCP))
        val enabled = availability.copy(allowDirectTcp = true)
        assertTrue(MtProtoFallbackPolicy.canAttempt(enabled, MtProtoFallbackRoute.DIRECT_TCP))
        assertEquals(
            listOf(
                MtProtoFallbackRoute.DIRECT_WSS,
                MtProtoFallbackRoute.DIRECT_TCP,
            ),
            MtProtoFallbackPolicy.orderedRoutes(enabled),
            "Native TCP must remain behind WSS even after explicit opt-in",
        )
    }
}
