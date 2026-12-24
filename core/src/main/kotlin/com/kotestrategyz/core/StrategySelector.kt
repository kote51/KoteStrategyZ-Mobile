package com.kotestrategyz.core

/**
 * Deterministic per-service profile selector. It only changes the service named
 * by a probe result; failures for Telegram cannot alter YouTube or Discord.
 */
class StrategySelector(
    profiles: List<StrategyProfile>,
    private val maxFailuresBeforeRollback: Int = 2,
) {
    private val profilesByService = profiles.groupBy { it.service }
    private val failures = mutableMapOf<Pair<ServiceId, String>, Int>()
    private val active = mutableMapOf<ServiceId, String>()

    init {
        require(maxFailuresBeforeRollback > 0)
        profiles.forEach { profile ->
            require(profilesByService[profile.service].orEmpty().count { it.id == profile.id } == 1) {
                "Duplicate profile id '${profile.id}' for ${profile.service}"
            }
        }
        ServiceId.values().forEach { service ->
            profilesByService[service].orEmpty().firstOrNull()?.let { active[service] = it.id }
        }
    }

    @Synchronized
    fun activeProfile(service: ServiceId): StrategyProfile? =
        profilesByService[service].orEmpty().firstOrNull { it.id == active[service] }

    fun profiles(service: ServiceId): List<StrategyProfile> = profilesByService[service].orEmpty().toList()

    /** Apply a real probe result. Returns the new active profile, if any. */
    @Synchronized
    fun record(result: ProbeResult): StrategyProfile? {
        val candidates = profilesByService[result.service].orEmpty()
        if (candidates.none { it.id == result.profileId }) return activeProfile(result.service)
        val key = result.service to result.profileId
        if (result.passed) {
            failures[key] = 0
            active[result.service] = result.profileId
            return activeProfile(result.service)
        }
        val count = (failures[key] ?: 0) + 1
        failures[key] = count
        if (count < maxFailuresBeforeRollback) return activeProfile(result.service)
        val fallback = candidates.firstOrNull {
            it.id != result.profileId && (failures[it.service to it.id] ?: 0) == 0
        }
        if (fallback != null) active[result.service] = fallback.id
        return activeProfile(result.service)
    }
}
