package com.kotestrategyz.core

/**
 * Loads the community-tested ByeByeDPI command-line presets.
 *
 * The source list is bundled as data with its original attribution. Android-only
 * unsupported flags are filtered before a preset can enter an automatic trial.
 */
object StrategyCatalog {
    const val DEFAULT_MAX_PROFILES_PER_SERVICE = 64
    private val unsupportedAndroidFlags = setOf("-S", "--md5sig", "-Y", "--drop-sack")

    fun parseByeByeDpi(
        lines: Iterable<String>,
        services: List<ServiceId> = ServiceId.values().toList(),
        maxProfilesPerService: Int = DEFAULT_MAX_PROFILES_PER_SERVICE,
    ): List<StrategyProfile> {
        require(maxProfilesPerService > 0)
        val candidates = lines.asSequence()
            .map(String::trim)
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .filterNot { line -> unsupportedAndroidFlags.any { flag ->
                line.split(Regex("\\s+")).contains(flag)
            } }
            .map { it.split(Regex("\\s+")).filter(String::isNotBlank) }
            .filter { args -> args.isNotEmpty() && args.first().startsWith("-") }
            .take(maxProfilesPerService)
            .toList()

        return services.flatMap { service ->
            candidates.mapIndexed { index, args ->
                StrategyProfile(
                    id = "bbdpi-${(index + 1).toString().padStart(3, '0')}-${service.name.lowercase()}",
                    service = service,
                    engineArgs = listOf("ciadpi") + args,
                    description = "ByeByeDPI community preset #${index + 1}; Android-compatible flags only",
                )
            }
        }
    }
}
