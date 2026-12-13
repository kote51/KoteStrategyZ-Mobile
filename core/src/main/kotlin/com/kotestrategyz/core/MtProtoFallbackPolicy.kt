package com.kotestrategyz.core

/** Telegram relay route families reviewed for the optional no-AWG fallback. */
enum class MtProtoFallbackRoute {
    DIRECT_WSS,
    CLOUDFLARE_PROXY_WSS,
    CLOUDFLARE_WORKER_WSS,
    DIRECT_TCP,
}

enum class MtProtoNetworkMode {
    /** Upstream sockets must remain inside the currently active AmneziaWG tunnel. */
    AMNEZIAWG,
    /** No VPN is active; every socket must be explicitly bound to a validated physical Network. */
    PHYSICAL_NETWORK,
}

data class MtProtoFallbackAvailability(
    val mode: MtProtoNetworkMode,
    val physicalNetworkValidated: Boolean,
    val awgTunnelReady: Boolean,
    val workerConfigured: Boolean = false,
    val cloudflareProxyConfigured: Boolean = false,
    val allowDirectTcp: Boolean = false,
    /** Set only after the adapter has bound both DNS and sockets to the same Android Network. */
    val physicalNetworkBindingVerified: Boolean = false,
)

/**
 * Fail-closed route admission for the optional Telegram-only fallback.
 *
 * This is a pure policy gate, not a socket implementation. Android adapters must
 * enforce the selected Network for DNS and every socket before enabling PHYSICAL_NETWORK.
 */
object MtProtoFallbackPolicy {
    fun orderedRoutes(availability: MtProtoFallbackAvailability): List<MtProtoFallbackRoute> {
        if (availability.mode == MtProtoNetworkMode.AMNEZIAWG && !availability.awgTunnelReady) {
            return emptyList()
        }
        if (availability.mode == MtProtoNetworkMode.PHYSICAL_NETWORK &&
            (!availability.physicalNetworkValidated || !availability.physicalNetworkBindingVerified)
        ) {
            return emptyList()
        }

        return buildList {
            add(MtProtoFallbackRoute.DIRECT_WSS)
            if (availability.workerConfigured) add(MtProtoFallbackRoute.CLOUDFLARE_WORKER_WSS)
            if (availability.cloudflareProxyConfigured) add(MtProtoFallbackRoute.CLOUDFLARE_PROXY_WSS)
            // Direct TCP is intentionally opt-in. It must never be an implicit
            // escape hatch around a blocked/failed WSS route.
            if (availability.allowDirectTcp) add(MtProtoFallbackRoute.DIRECT_TCP)
        }
    }

    fun canAttempt(availability: MtProtoFallbackAvailability, route: MtProtoFallbackRoute): Boolean =
        route in orderedRoutes(availability)
}
