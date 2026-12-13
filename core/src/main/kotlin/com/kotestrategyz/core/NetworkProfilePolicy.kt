package com.kotestrategyz.core

/** Coarse Android transport class. The platform adapter maps ConnectivityManager capabilities to this enum. */
enum class NetworkKind { WIFI, CELLULAR, ETHERNET, OTHER }

/** User preferences applied when a matching network becomes the active default network. */
data class NetworkProfile(
    val strategyProfileId: String,
    val ipFamilyMode: IpFamilyMode = IpFamilyMode.AUTO,
    val enabled: Boolean = true,
) {
    init {
        require(strategyProfileId.isNotBlank())
    }
}

data class NetworkProfileDecision(
    val networkKind: NetworkKind,
    val profile: NetworkProfile,
    val reconnectRequired: Boolean,
    val reason: String,
)

/**
 * Pure per-network profile selection. It does not inspect Android state or reconnect VPN;
 * the platform adapter supplies the active network kind and stable network identity.
 */
object NetworkProfileSelector {
    fun select(
        networkKind: NetworkKind,
        profiles: Map<NetworkKind, NetworkProfile>,
        defaultProfile: NetworkProfile,
        previousNetworkIdentity: String? = null,
        currentNetworkIdentity: String? = null,
        previousProfile: NetworkProfile? = null,
    ): NetworkProfileDecision {
        val configured = profiles[networkKind]
        val selected = configured?.takeIf { it.enabled } ?: defaultProfile
        val identityChanged = previousNetworkIdentity != currentNetworkIdentity
        val profileChanged = previousProfile != selected
        val reconnect = previousNetworkIdentity == null || identityChanged || profileChanged

        val reason = when {
            previousNetworkIdentity == null && configured != null && !configured.enabled -> "Network profile disabled; using default"
            previousNetworkIdentity == null -> "Initial network profile selection"
            configured != null && !configured.enabled -> "Network profile disabled; using default"
            identityChanged && profileChanged -> "Network and profile changed"
            identityChanged -> "Active network changed"
            profileChanged -> "Network profile changed"
            else -> "Network and profile unchanged"
        }
        return NetworkProfileDecision(networkKind, selected, reconnect, reason)
    }
}
