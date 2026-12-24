package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals

class MtProtoRouteModePolicyTest {
    private val ready = MtProtoRouteAvailability(
        awgNetworkReady = true,
        physicalNetworkValidated = true,
        physicalNetworkBindingVerified = true,
    )


    @Test
    fun freshInstallDefaultUsesAutoAndFallsBackToVerifiedPhysicalNetwork() {
        assertEquals(MtProtoRouteMode.AUTO, MtProtoRouteMode.DEFAULT)
        assertEquals(
            MtProtoUpstreamRoute.PHYSICAL_NETWORK,
            MtProtoRouteModePolicy.select(
                MtProtoRouteMode.DEFAULT,
                ready.copy(awgNetworkReady = false),
            ),
        )
    }

    @Test
    fun autoPrefersAwgWhenBothRoutesAreAvailable() {
        assertEquals(
            MtProtoUpstreamRoute.AMNEZIAWG,
            MtProtoRouteModePolicy.select(MtProtoRouteMode.AUTO, ready),
        )
    }

    @Test
    fun autoFallsBackOnlyToVerifiedPhysicalNetworkWhenAwgIsUnavailable() {
        assertEquals(
            MtProtoUpstreamRoute.PHYSICAL_NETWORK,
            MtProtoRouteModePolicy.select(
                MtProtoRouteMode.AUTO,
                ready.copy(awgNetworkReady = false),
            ),
        )
    }

    @Test
    fun awgOnlyNeverFallsBackToPhysicalNetwork() {
        assertEquals(
            MtProtoUpstreamRoute.UNAVAILABLE,
            MtProtoRouteModePolicy.select(
                MtProtoRouteMode.AWG_ONLY,
                ready.copy(awgNetworkReady = false),
            ),
        )
    }

    @Test
    fun directOnlyNeverUsesAwgAndRequiresVerifiedPhysicalBinding() {
        assertEquals(
            MtProtoUpstreamRoute.PHYSICAL_NETWORK,
            MtProtoRouteModePolicy.select(
                MtProtoRouteMode.DIRECT_ONLY,
                ready,
            ),
        )
        assertEquals(
            MtProtoUpstreamRoute.UNAVAILABLE,
            MtProtoRouteModePolicy.select(
                MtProtoRouteMode.DIRECT_ONLY,
                ready.copy(physicalNetworkBindingVerified = false),
            ),
        )
    }

    @Test
    fun directWssAlwaysSelectsPhysicalNetworkEvenWhenAwgIsReady() {
        assertEquals(
            MtProtoUpstreamRoute.PHYSICAL_NETWORK,
            MtProtoRouteModePolicy.select(MtProtoRouteMode.DIRECT_WSS, ready),
        )
    }

    @Test
    fun directWssFailsClosedWithoutVerifiedPhysicalBinding() {
        assertEquals(
            MtProtoUpstreamRoute.UNAVAILABLE,
            MtProtoRouteModePolicy.select(
                MtProtoRouteMode.DIRECT_WSS,
                ready.copy(physicalNetworkBindingVerified = false),
            ),
        )
    }

    @Test
    fun noModeAttemptsAnUnvalidatedOrUnboundPhysicalNetwork() {
        val unsafe = MtProtoRouteAvailability(
            awgNetworkReady = false,
            physicalNetworkValidated = true,
            physicalNetworkBindingVerified = false,
        )
        MtProtoRouteMode.entries.forEach { mode ->
            assertEquals(
                MtProtoUpstreamRoute.UNAVAILABLE,
                MtProtoRouteModePolicy.select(mode, unsafe),
            )
        }
    }

    @Test
    fun autoRetainsExactAwgBindingWhenCandidateProbeTemporarilyFails() {
        assertEquals(
            MtProtoUpstreamRoute.AMNEZIAWG,
            MtProtoRouteModePolicy.retainCurrentAutoRoute(
                currentRoute = MtProtoUpstreamRoute.AMNEZIAWG,
                currentRouteIdentity = "awg:101",
                awgNetworkReady = true,
                awgRouteIdentity = "awg:101",
                physicalNetworkReady = true,
                physicalRouteIdentity = "physical:202",
            ),
        )
    }

    @Test
    fun autoRetainsExactPhysicalBindingWhenCandidateProbeTemporarilyFails() {
        assertEquals(
            MtProtoUpstreamRoute.PHYSICAL_NETWORK,
            MtProtoRouteModePolicy.retainCurrentAutoRoute(
                currentRoute = MtProtoUpstreamRoute.PHYSICAL_NETWORK,
                currentRouteIdentity = "physical:202",
                awgNetworkReady = true,
                awgRouteIdentity = "awg:101",
                physicalNetworkReady = true,
                physicalRouteIdentity = "physical:202",
            ),
        )
    }

    @Test
    fun autoDoesNotRetainRouteWhenItsNetworkOrAwgReadinessIsLost() {
        assertEquals(
            null,
            MtProtoRouteModePolicy.retainCurrentAutoRoute(
                MtProtoUpstreamRoute.AMNEZIAWG, "awg:101",
                awgNetworkReady = false, awgRouteIdentity = "awg:101",
                physicalNetworkReady = true, physicalRouteIdentity = "physical:202",
            ),
        )
        assertEquals(
            null,
            MtProtoRouteModePolicy.retainCurrentAutoRoute(
                MtProtoUpstreamRoute.PHYSICAL_NETWORK, "physical:202",
                awgNetworkReady = true, awgRouteIdentity = "awg:101",
                physicalNetworkReady = false, physicalRouteIdentity = "physical:202",
            ),
        )
        assertEquals(
            null,
            MtProtoRouteModePolicy.retainCurrentAutoRoute(
                MtProtoUpstreamRoute.PHYSICAL_NETWORK, "physical:202",
                awgNetworkReady = true, awgRouteIdentity = "awg:101",
                physicalNetworkReady = true, physicalRouteIdentity = "physical:303",
            ),
        )
    }

    @Test
    fun awgOnlyUsesAwgEvenWhenPhysicalRouteIsNotAvailable() {
        assertEquals(
            MtProtoUpstreamRoute.AMNEZIAWG,
            MtProtoRouteModePolicy.select(
                MtProtoRouteMode.AWG_ONLY,
                ready.copy(physicalNetworkValidated = false, physicalNetworkBindingVerified = false),
            ),
        )
    }
}
