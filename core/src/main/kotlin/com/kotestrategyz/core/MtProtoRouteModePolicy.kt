package com.kotestrategyz.core

/** User-selected upstream routing policy for the local MTProto relay. */
enum class MtProtoRouteMode {
    /** Prefer the AWG tunnel; use a verified physical Network only when AWG is unavailable. */
    AUTO,
    /** Never open an upstream socket outside the AmneziaWG Network. */
    AWG_ONLY,
    /** Never use the AmneziaWG tunnel; bind every upstream socket to a physical Network. */
    DIRECT_ONLY,
    /** Physical-network WSS only. Never fall back to native TCP or the AWG tunnel. */
    DIRECT_WSS;

    companion object {
        /** Fresh installs use verified AUTO routing; saved explicit modes always win. */
        val DEFAULT: MtProtoRouteMode = AUTO
    }
}

enum class MtProtoUpstreamRoute {
    AMNEZIAWG,
    PHYSICAL_NETWORK,
    UNAVAILABLE,
}

data class MtProtoRouteAvailability(
    val awgNetworkReady: Boolean,
    val physicalNetworkValidated: Boolean,
    /** True only when the caller installs network-scoped DNS and pre-connect socket binding for this Network. */
    val physicalNetworkBindingVerified: Boolean,
)

/**
 * Pure fail-closed route decision. Android must enforce the selected Network for
 * both DNS and every upstream socket; this policy never performs network I/O.
 */
object MtProtoRouteModePolicy {
    fun select(
        mode: MtProtoRouteMode,
        availability: MtProtoRouteAvailability,
    ): MtProtoUpstreamRoute = when (mode) {
        MtProtoRouteMode.AUTO -> when {
            availability.awgNetworkReady -> MtProtoUpstreamRoute.AMNEZIAWG
            physicalRouteReady(availability) -> MtProtoUpstreamRoute.PHYSICAL_NETWORK
            else -> MtProtoUpstreamRoute.UNAVAILABLE
        }
        MtProtoRouteMode.AWG_ONLY ->
            if (availability.awgNetworkReady) MtProtoUpstreamRoute.AMNEZIAWG
            else MtProtoUpstreamRoute.UNAVAILABLE
        MtProtoRouteMode.DIRECT_ONLY,
        MtProtoRouteMode.DIRECT_WSS ->
            if (physicalRouteReady(availability)) MtProtoUpstreamRoute.PHYSICAL_NETWORK
            else MtProtoUpstreamRoute.UNAVAILABLE
    }

    /**
     * Retain an already selected AUTO route after a transient data-plane probe
     * failure only while the exact underlying Network is still independently
     * known to be ready. A different Network or stale AWG handshake must not
     * inherit the old binding.
     */
    fun retainCurrentAutoRoute(
        currentRoute: MtProtoUpstreamRoute,
        currentRouteIdentity: String,
        awgNetworkReady: Boolean,
        awgRouteIdentity: String?,
        physicalNetworkReady: Boolean,
        physicalRouteIdentity: String?,
    ): MtProtoUpstreamRoute? = when (currentRoute) {
        MtProtoUpstreamRoute.AMNEZIAWG ->
            currentRoute.takeIf { awgNetworkReady && currentRouteIdentity == awgRouteIdentity }
        MtProtoUpstreamRoute.PHYSICAL_NETWORK ->
            currentRoute.takeIf { physicalNetworkReady && currentRouteIdentity == physicalRouteIdentity }
        MtProtoUpstreamRoute.UNAVAILABLE -> null
    }

    private fun physicalRouteReady(availability: MtProtoRouteAvailability): Boolean =
        availability.physicalNetworkValidated && availability.physicalNetworkBindingVerified
}
