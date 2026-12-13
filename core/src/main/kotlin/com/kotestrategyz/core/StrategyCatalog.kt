package com.kotestrategyz.core

/**
 * Supplies command-line profiles accepted by the bundled ByeDPI v0.13 parser.
 *
 * The upstream community catalog contains options from newer ByeDPI releases
 * and desktop-only flags. Passing those through unchanged makes ciadpi exit
 * before opening its SOCKS listener. Keep this conservative Android-safe set
 * explicit; expand it only with parser-level regression coverage.
 */
object StrategyCatalog {
    private val androidV013Presets = listOf(
        listOf("-s1"),
        listOf("-d1"),
        listOf("-q1"),
        listOf("-o1+s"),
        listOf("-r1+s"),
        listOf("-s1", "-r1+s"),
        listOf("-d1", "-r1+s"),
        listOf("-s1", "-q1"),
    )

    /** Stable family IDs persisted by Android network profiles (service suffix is added at resolution). */
    fun androidV013FamilyIds(): List<String> =
        androidV013Presets.indices.map { "bbdpi-v013-${it + 1}" }

    fun isAndroidV013FamilyId(id: String): Boolean =
        id in androidV013FamilyIds()

    /** Resolves a persisted family choice to the concrete per-service engine profile. */
    fun resolveAndroidV013Family(familyId: String, service: ServiceId): StrategyProfile? {
        val index = androidV013FamilyIds().indexOf(familyId)
        if (index < 0) return null
        val args = androidV013Presets[index]
        return StrategyProfile(
            id = "$familyId-${service.name.lowercase()}",
            service = service,
            engineArgs = listOf("ciadpi") + args,
            description = "ByeDPI v0.13 Android-safe preset #${index + 1}",
        )
    }

    fun parseByeByeDpi(
        lines: Iterable<String>,
        services: List<ServiceId> = ServiceId.values().toList(),
        maxProfilesPerService: Int = 24,
    ): List<StrategyProfile> {
        require(maxProfilesPerService > 0)
        // Fail early if the bundled source catalog is missing or empty, but
        // never pass its mixed-version flags directly to the v0.13 engine.
        require(lines.any { it.isNotBlank() && !it.trimStart().startsWith("#") }) {
            "ByeDPI strategy catalog is empty"
        }
        val candidates = androidV013Presets.take(maxProfilesPerService)

        return services.flatMap { service ->
            candidates.indices.mapNotNull { index ->
                resolveAndroidV013Family("bbdpi-v013-${index + 1}", service)
            }
        }
    }
}
