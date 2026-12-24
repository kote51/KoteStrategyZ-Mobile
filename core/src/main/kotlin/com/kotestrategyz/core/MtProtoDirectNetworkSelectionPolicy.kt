package com.kotestrategyz.core

/** Physical transport class used by DIRECT Network selection. */
enum class MtProtoPhysicalTransport {
    WIFI,
    CELLULAR,
    ETHERNET,
    OTHER,
}

/** A redacted, immutable snapshot of one Android physical Network. */
data class MtProtoDirectNetworkCandidate(
    val networkHandle: Long,
    val transport: MtProtoPhysicalTransport,
    val validated: Boolean,
    val vpn: Boolean,
    val active: Boolean,
)

/**
 * Deterministic DIRECT Network selection. A valid sticky binding wins first;
 * otherwise Android's active physical default wins, then Wi-Fi, cellular, Ethernet.
 */
object MtProtoDirectNetworkSelectionPolicy {
    const val INVALID_NETWORK_GRACE_MS: Long = 3_000L

    fun select(
        candidates: List<MtProtoDirectNetworkCandidate>,
        preferredNetworkHandle: Long? = null,
    ): MtProtoDirectNetworkCandidate? {
        val suitable = candidates.filter {
            it.validated && !it.vpn && it.transport != MtProtoPhysicalTransport.OTHER
        }
        preferredNetworkHandle?.let { handle ->
            suitable.firstOrNull { it.networkHandle == handle }?.let { return it }
        }
        suitable.firstOrNull { it.active }?.let { return it }
        return suitable.minByOrNull {
            when (it.transport) {
                MtProtoPhysicalTransport.WIFI -> 0
                MtProtoPhysicalTransport.CELLULAR -> 1
                MtProtoPhysicalTransport.ETHERNET -> 2
                MtProtoPhysicalTransport.OTHER -> 3
            }
        }
    }

    /**
     * Virtual-clock friendly grace policy. A valid bound Network is retained
     * indefinitely; an invalid/lost one is retained only while the 3s grace
     * window has not elapsed, allowing transient capability changes to recover.
     */
    fun shouldRetainBinding(
        boundNetworkHandle: Long,
        candidates: List<MtProtoDirectNetworkCandidate>,
        invalidSinceMs: Long?,
        nowMs: Long,
    ): Boolean {
        val bound = candidates.firstOrNull { it.networkHandle == boundNetworkHandle }
        if (bound != null && bound.validated && !bound.vpn &&
            bound.transport != MtProtoPhysicalTransport.OTHER
        ) return true
        val invalidSince = invalidSinceMs ?: return false
        return nowMs >= invalidSince && nowMs - invalidSince < INVALID_NETWORK_GRACE_MS
    }
}
