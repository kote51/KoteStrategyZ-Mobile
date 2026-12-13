package com.kotestrategyz.android

import android.content.SharedPreferences
import org.json.JSONObject
import com.kotestrategyz.core.IpFamilyMode
import com.kotestrategyz.core.NetworkKind
import com.kotestrategyz.core.NetworkProfile
import com.kotestrategyz.core.StrategyCatalog

/** User-visible profile slots. Wi-Fi slots are distinct; matching a device network is a later adapter step. */
enum class NetworkProfileSlot { HOME_WIFI, MOBILE, PUBLIC_WIFI, CUSTOM }

data class StoredNetworkProfile(
    val networkKind: NetworkKind,
    val profile: NetworkProfile,
    /** Optional opaque SHA-256 identity token; never store SSID, BSSID, or raw network names. */
    val networkIdentityHash: String? = null,
) {
    init {
        require(networkIdentityHash == null || networkIdentityHash.matches(Regex("(?i)[0-9a-f]{64}")))
    }
}

data class NetworkProfileSettings(
    val defaultProfile: NetworkProfile = NetworkProfile("bbdpi-v013-1", IpFamilyMode.AUTO),
    val profiles: Map<NetworkProfileSlot, StoredNetworkProfile> = emptyMap(),
    val autoSwitchEnabled: Boolean = true,
    val pinnedSlot: NetworkProfileSlot? = null,
) {
    init {
        require(pinnedSlot == null || profiles[pinnedSlot]?.profile?.enabled == true)
        require(profiles[NetworkProfileSlot.HOME_WIFI]?.networkKind == null ||
            profiles.getValue(NetworkProfileSlot.HOME_WIFI).networkKind == NetworkKind.WIFI)
        require(profiles[NetworkProfileSlot.PUBLIC_WIFI]?.networkKind == null ||
            profiles.getValue(NetworkProfileSlot.PUBLIC_WIFI).networkKind == NetworkKind.WIFI)
        require(profiles[NetworkProfileSlot.MOBILE]?.networkKind == null ||
            profiles.getValue(NetworkProfileSlot.MOBILE).networkKind == NetworkKind.CELLULAR)
    }
}

/**
 * Versioned persistence for named network profiles. Corrupt/unknown data is rejected
 * without overwriting the user's last stored value. Network matching/reconnect is
 * intentionally kept out of this store and must be performed by a separate adapter.
 */
class NetworkProfileStore(private val preferences: SharedPreferences) {
    companion object {
        private const val KEY = "ksz_network_profiles_v1"
        private const val SCHEMA_VERSION = 1
    }

    fun load(): NetworkProfileSettings? {
        val raw = preferences.getString(KEY, null) ?: return null
        return runCatching {
            val root = JSONObject(raw)
            require(root.getInt("version") == SCHEMA_VERSION) { "NETWORK_PROFILE_VERSION_UNSUPPORTED" }
            val defaultProfile = decodeProfile(root.getJSONObject("default"))
            val profileObject = root.getJSONObject("profiles")
            val profiles = NetworkProfileSlot.values().mapNotNull { slot ->
                if (!profileObject.has(slot.name)) return@mapNotNull null
                val item = profileObject.getJSONObject(slot.name)
                val kind = NetworkKind.valueOf(item.getString("network_kind"))
                val profile = decodeProfile(item.getJSONObject("profile"))
                val identityHash = item.optString("network_identity_hash").takeIf { it.isNotBlank() }
                slot to StoredNetworkProfile(kind, profile, identityHash)
            }.toMap()
            val pinned = root.optString("pinned_slot").takeIf { it.isNotBlank() }
                ?.let(NetworkProfileSlot::valueOf)
            NetworkProfileSettings(
                defaultProfile = defaultProfile,
                profiles = profiles,
                autoSwitchEnabled = root.optBoolean("auto_switch_enabled", true),
                pinnedSlot = pinned,
            )
        }.getOrNull()
    }

    fun save(settings: NetworkProfileSettings): Boolean = runCatching {
        val root = JSONObject()
            .put("version", SCHEMA_VERSION)
            .put("default", encodeProfile(settings.defaultProfile))
            .put("auto_switch_enabled", settings.autoSwitchEnabled)
            .put("pinned_slot", settings.pinnedSlot?.name ?: "")
        val profileObject = JSONObject()
        settings.profiles.forEach { (slot, stored) ->
            profileObject.put(slot.name, JSONObject()
                .put("network_kind", stored.networkKind.name)
                .put("profile", encodeProfile(stored.profile))
                .put("network_identity_hash", stored.networkIdentityHash ?: ""))
        }
        root.put("profiles", profileObject)
        preferences.edit().putString(KEY, root.toString()).commit()
    }.getOrDefault(false)

    fun clear(): Boolean = preferences.edit().remove(KEY).commit()

    private fun encodeProfile(profile: NetworkProfile): JSONObject =
        JSONObject()
            .put("strategy_profile_id", profile.strategyProfileId)
            .put("ip_family_mode", profile.ipFamilyMode.name)
            .put("enabled", profile.enabled)

    private fun decodeProfile(value: JSONObject): NetworkProfile {
        val storedId = value.getString("strategy_profile_id")
        // Migrate the former generic default without losing saved network slots.
        val strategyId = if (storedId == "balanced") "bbdpi-v013-1" else storedId
        require(StrategyCatalog.isAndroidV013FamilyId(strategyId)) { "NETWORK_PROFILE_STRATEGY_UNSUPPORTED" }
        return NetworkProfile(
            strategyProfileId = strategyId,
            ipFamilyMode = IpFamilyMode.valueOf(value.getString("ip_family_mode")),
            enabled = value.optBoolean("enabled", true),
        )
    }
}
