package com.kotestrategyz.android

import android.content.Context
import com.kotestrategyz.core.NetworkKind
import com.kotestrategyz.core.NetworkProfile
import com.kotestrategyz.core.NetworkProfileDecision
import com.kotestrategyz.core.NetworkProfileSelector
import com.kotestrategyz.core.ServiceId
import com.kotestrategyz.core.StrategyProfile
import com.kotestrategyz.core.StrategyCatalog
import java.security.MessageDigest

/**
 * Resolves a validated physical network to a persisted KSZ profile.
 *
 * It only selects and reports policy. It never reconnects AWG, starts/stops a
 * VpnService, or changes routes. Wi-Fi slots require an exact opaque identity
 * hash match; an unknown Wi-Fi is never guessed to be Home or Public Wi-Fi.
 */
class NetworkProfileRuntime(context: Context) {
    private val store = NetworkProfileStore(
        context.getSharedPreferences("ksz_network_profiles", Context.MODE_PRIVATE)
    )
    private var previousIdentity: String? = null
    private var previousProfile: NetworkProfile? = null
    private var previousNetworkKind: NetworkKind? = null

    @Synchronized
    fun rememberCurrentNetwork(snapshot: NetworkSnapshot, slot: NetworkProfileSlot): Boolean {
        if (!snapshot.validated || !snapshot.hasInternetCapability) return false
        val kind = when (snapshot.kind) {
            AndroidNetworkKind.WIFI -> NetworkKind.WIFI
            AndroidNetworkKind.CELLULAR -> NetworkKind.CELLULAR
            AndroidNetworkKind.ETHERNET -> NetworkKind.ETHERNET
            AndroidNetworkKind.OTHER -> NetworkKind.OTHER
        }
        val compatible = when (slot) {
            NetworkProfileSlot.HOME_WIFI, NetworkProfileSlot.PUBLIC_WIFI -> kind == NetworkKind.WIFI
            NetworkProfileSlot.MOBILE -> kind == NetworkKind.CELLULAR
            NetworkProfileSlot.CUSTOM -> kind == NetworkKind.ETHERNET || kind == NetworkKind.OTHER
        }
        if (!compatible) return false
        val settings = store.load() ?: NetworkProfileSettings()
        val profile = settings.defaultProfile
        val identity = if (kind == NetworkKind.WIFI) identityHash(snapshot) ?: return false else null
        val updated = settings.copy(
            profiles = settings.profiles + (slot to StoredNetworkProfile(kind, profile, identity)),
        )
        return store.save(updated)
    }

    @Synchronized
    fun evaluate(snapshot: NetworkSnapshot): NetworkProfileDecision? {
        if (!snapshot.validated || !snapshot.hasInternetCapability ||
            (!snapshot.hasIpv4 && !snapshot.hasIpv6)
        ) return null

        val settings = store.load() ?: NetworkProfileSettings()
        val identity = identityHash(snapshot)
        val kind = when (snapshot.kind) {
            AndroidNetworkKind.WIFI -> NetworkKind.WIFI
            AndroidNetworkKind.CELLULAR -> NetworkKind.CELLULAR
            AndroidNetworkKind.ETHERNET -> NetworkKind.ETHERNET
            AndroidNetworkKind.OTHER -> NetworkKind.OTHER
        }

        val selectedStored = when {
            settings.pinnedSlot != null ->
                settings.profiles[settings.pinnedSlot]
            !settings.autoSwitchEnabled -> null
            kind == NetworkKind.WIFI -> settings.profiles.entries
                .filter { (slot, stored) ->
                    slot in setOf(NetworkProfileSlot.HOME_WIFI, NetworkProfileSlot.PUBLIC_WIFI, NetworkProfileSlot.CUSTOM) &&
                        stored.networkKind == NetworkKind.WIFI &&
                        stored.profile.enabled &&
                        stored.networkIdentityHash != null &&
                        stored.networkIdentityHash.equals(identity, ignoreCase = true)
                }
                .map { it.value }
                .singleOrNull()
            kind == NetworkKind.CELLULAR ->
                settings.profiles[NetworkProfileSlot.MOBILE]
                    ?.takeIf { it.networkKind == NetworkKind.CELLULAR && it.profile.enabled }
            else -> settings.profiles[NetworkProfileSlot.CUSTOM]
                ?.takeIf { it.networkKind == kind && it.profile.enabled }
        }

        val configured = selectedStored?.let { mapOf(kind to it.profile) }.orEmpty()
        val decision = NetworkProfileSelector.select(
            networkKind = kind,
            profiles = configured,
            defaultProfile = settings.defaultProfile,
            previousNetworkIdentity = previousIdentity,
            currentNetworkIdentity = identity,
            previousProfile = previousProfile,
            previousNetworkKind = previousNetworkKind,
        )
        previousIdentity = identity
        previousProfile = decision.profile
        previousNetworkKind = kind
        return decision
    }

    /**
     * Resolves the selected network policy to concrete, service-specific ByeDPI profiles.
     * A missing/unvalidated physical snapshot leaves the caller's known-good fallback intact.
     */
    @Synchronized
    fun resolveServiceProfiles(
        snapshot: NetworkSnapshot?,
        services: List<ServiceId>,
        fallbackProfiles: List<StrategyProfile>,
    ): Map<ServiceId, StrategyProfile> {
        val selectedFamily = snapshot?.let(::evaluate)
            ?.profile?.strategyProfileId
            ?.takeIf(StrategyCatalog::isAndroidV013FamilyId)
        val fallbackByService = fallbackProfiles.associateBy { it.service }
        return services.mapNotNull { service ->
            val selected = selectedFamily?.let { family ->
                StrategyCatalog.resolveAndroidV013Family(family, service)
            }
            (selected ?: fallbackByService[service])?.let { service to it }
        }.toMap()
    }

    @Synchronized
    fun currentSettings(): NetworkProfileSettings =
        store.load() ?: NetworkProfileSettings()

    /** Auto mode clears a manual pin; it never triggers a VPN reconnect. */
    @Synchronized
    fun setAutomaticSelection(enabled: Boolean): Boolean {
        val current = currentSettings()
        return store.save(current.copy(
            autoSwitchEnabled = enabled,
            pinnedSlot = if (enabled) null else current.pinnedSlot,
        ))
    }

    /** Manual pinning is accepted only for an existing, enabled profile. */
    @Synchronized
    fun pinProfile(slot: NetworkProfileSlot): Boolean {
        val current = currentSettings()
        if (current.profiles[slot]?.profile?.enabled != true) return false
        return store.save(current.copy(autoSwitchEnabled = false, pinnedSlot = slot))
    }

    @Synchronized
    fun clearPinAndEnableAutomaticSelection(): Boolean =
        store.save(currentSettings().copy(autoSwitchEnabled = true, pinnedSlot = null))

    /** Updates only the policy fields; network identity remains unchanged. */
    @Synchronized
    fun updateProfilePolicy(
        slot: NetworkProfileSlot,
        strategyProfileId: String,
        ipFamilyMode: com.kotestrategyz.core.IpFamilyMode,
        enabled: Boolean,
    ): Boolean {
        if (!StrategyCatalog.isAndroidV013FamilyId(strategyProfileId.trim())) return false
        val current = currentSettings()
        val stored = current.profiles[slot] ?: return false
        val updated = stored.copy(
            profile = stored.profile.copy(
                strategyProfileId = strategyProfileId.trim(),
                ipFamilyMode = ipFamilyMode,
                enabled = enabled,
            )
        )
        val nextProfiles = current.profiles + (slot to updated)
        val nextPin = current.pinnedSlot?.takeUnless { it == slot && !enabled }
        return store.save(current.copy(profiles = nextProfiles, pinnedSlot = nextPin))
    }

    private fun identityHash(snapshot: NetworkSnapshot): String? {
        val fingerprint = snapshot.linkFingerprint.takeIf { it.isNotBlank() && it != "|dns:" } ?: return null
        val material = "${snapshot.kind.name}|$fingerprint"
        return MessageDigest.getInstance("SHA-256")
            .digest(material.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
}
