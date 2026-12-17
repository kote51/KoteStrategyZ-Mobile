package com.kotestrategyz.core

/**
 * Supplies a conservative Android-safe profile subset for the pinned
 * ByeByeDPI v1.8.3 native parser. The persisted bbdpi-v013 family IDs are
 * retained for settings compatibility; the actual worker now uses v1.8.3.
 * The larger upstream strategy catalog remains separate until the Strategy
 * Lab has per-host testing and verified last-known-good adoption.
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

    /**
     * Parses the pinned romanvht/ByeByeDPI v1.8.3 strategy file without
     * translating or filtering its command-line tokens. This larger catalog
     * remains separate from the conservative default profile set; the
     * Strategy Lab must validate candidates before adopting them.
     */
    fun parseUpstreamV17Catalog(
        lines: Iterable<String>,
        services: List<ServiceId> = ServiceId.values().toList(),
        maxProfilesPerService: Int = 64,
    ): List<StrategyProfile> {
        require(maxProfilesPerService in 1..128)
        val candidates = lines.mapIndexedNotNull { lineIndex, raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) {
                null
            } else {
                require(line.length <= 4096) { "ByeByeDPI strategy line is too long" }
                val tokens = line.split(Regex("\\s+"))
                require(tokens.isNotEmpty() && tokens.first().startsWith("-")) {
                    "Invalid ByeByeDPI strategy at line ${lineIndex + 1}"
                }
                require(tokens.size <= 256 && tokens.none { token -> token.any { it.isISOControl() } }) {
                    "Invalid ByeByeDPI strategy tokens at line ${lineIndex + 1}"
                }
                (lineIndex + 1) to tokens
            }
        }.take(maxProfilesPerService)

        require(candidates.isNotEmpty()) { "ByeByeDPI upstream strategy catalog is empty" }
        return services.flatMap { service ->
            candidates.map { (sourceLine, tokens) ->
                StrategyProfile(
                    id = "byebye-v17-$sourceLine-${service.name.lowercase()}",
                    service = service,
                    engineArgs = listOf("ciadpi") + tokens,
                    description = "ByeByeDPI v1.8.3 upstream strategy #$sourceLine",
                )
            }
        }
    }

    fun parseByeByeDpi(
        lines: Iterable<String>,
        services: List<ServiceId> = ServiceId.values().toList(),
        maxProfilesPerService: Int = 24,
    ): List<StrategyProfile> {
        require(maxProfilesPerService > 0)
        // Fail early if the bundled source catalog is missing or empty. The
        // live worker uses the pinned v1.8.3 parser; only this known-safe
        // Android subset is selected by default until the Strategy Lab adopts
        // individually tested upstream candidates.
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
