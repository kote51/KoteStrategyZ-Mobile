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

    fun androidV013FamilyIds(): List<String> =
        androidV013Presets.indices.map { "bbdpi-v013-${it + 1}" }

    fun isAndroidV013FamilyId(id: String): Boolean =
        id in androidV013FamilyIds()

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
     * Bounded structural parser for the pinned v1.8.3 upstream strategy file.
     * It deliberately does not enable candidates or claim that arbitrary
     * native options are semantically safe; that requires Strategy Lab tests.
     * Argument order and the upstream {sni} placeholder are preserved exactly.
     */
    fun parseUpstreamV17Catalog(
        lines: Iterable<String>,
        services: List<ServiceId> = ServiceId.values().toList(),
        maxProfilesPerService: Int = 64,
        maxCatalogLines: Int = 128,
    ): List<StrategyProfile> {
        require(maxProfilesPerService in 1..128)
        require(maxCatalogLines in 1..256)
        require(services.isNotEmpty()) { "ByeByeDPI strategy services are empty" }
        require(services.distinct().size == services.size) { "ByeByeDPI strategy services contain duplicates" }

        val candidates = mutableListOf<Pair<Int, List<String>>>()
        lines.forEachIndexed { index, raw ->
            val lineNumber = index + 1
            require(lineNumber <= maxCatalogLines) { "ByeByeDPI strategy catalog exceeds $maxCatalogLines lines" }
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed

            require(line.length <= 4096) { "ByeByeDPI strategy line $lineNumber is too long" }
            val tokens = line.split(Regex("\\s+"))
            require(tokens.isNotEmpty() && tokens.first().startsWith("-")) {
                "Invalid ByeByeDPI strategy at line $lineNumber: expected an option"
            }
            require(tokens.size <= 256) { "ByeByeDPI strategy line $lineNumber has too many tokens" }
            require(tokens.all { token ->
                token.length <= 256 &&
                    token.none(Char::isISOControl) &&
                    token.none(Char::isWhitespace)
            }) { "Invalid ByeByeDPI strategy token at line $lineNumber" }
            candidates += lineNumber to tokens
            require(candidates.size <= maxProfilesPerService) {
                "ByeByeDPI strategy catalog exceeds $maxProfilesPerService profiles per service"
            }
        }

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
