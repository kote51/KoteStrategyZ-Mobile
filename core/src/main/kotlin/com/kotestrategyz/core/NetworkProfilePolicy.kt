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
        previousNetworkKind: NetworkKind? = null,
    ): NetworkProfileDecision {
        val configured = profiles[networkKind]
        val selected = configured?.takeIf { it.enabled } ?: defaultProfile
        // Missing identity is normal on some Android transports. Treating null != null
        // as a network change caused every connectivity callback to request a rebind.
        val identityChanged = previousNetworkIdentity != null && currentNetworkIdentity != null &&
            previousNetworkIdentity != currentNetworkIdentity
        val networkKindChanged = previousNetworkKind != null && previousNetworkKind != networkKind
        val firstSelection = previousProfile == null
        val profileChanged = previousProfile != selected
        val reconnect = firstSelection || networkKindChanged || identityChanged || profileChanged

        val reason = when {
            firstSelection && configured != null && !configured.enabled -> "Network profile disabled; using default"
            firstSelection -> "Initial network profile selection"
            configured != null && !configured.enabled -> "Network profile disabled; using default"
            networkKindChanged && profileChanged -> "Network kind and profile changed"
            networkKindChanged -> "Network kind changed"
            identityChanged && profileChanged -> "Network and profile changed"
            identityChanged -> "Active network changed"
            profileChanged -> "Network profile changed"
            else -> "Network and profile unchanged"
        }
        return NetworkProfileDecision(networkKind, selected, reconnect, reason)
    }
}
