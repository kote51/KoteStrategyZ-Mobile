package com.kotestrategyz.core

/**
 * Builds a reviewable AWG config candidate without touching the live tunnel.
 *
 * The current Android GoBackend owns AllowedIPs at tunnel creation time. This
 * planner deliberately supports only a single-peer config and CIDR rules;
 * domain resolution and multi-peer selection require a separate, explicit
 * routing policy and are rejected rather than guessed.
 */
object WhitelistAwgConfigPlanner {
    const val MAX_CONFIG_CHARS = 256 * 1024

    data class Plan(
        val configText: String,
        val addedCidrs: List<String>,
        val unchangedCidrs: List<String>,
    )

    fun plan(configText: String, rules: List<WhitelistRule>): Result<Plan> = runCatching {
        require(configText.isNotBlank() && configText.length <= MAX_CONFIG_CHARS) {
            "AWG_CONFIG_SIZE_INVALID"
        }
        require(rules.isNotEmpty()) { "WHITELIST_RULES_EMPTY" }
        require(rules.all { it.purpose == WhitelistPurpose.DIRECT_BYPASS }) {
            "WHITELIST_PURPOSE_NOT_DIRECT_BYPASS"
        }
        require(rules.all { it.type == WhitelistRuleType.IP_CIDR }) {
            "WHITELIST_DOMAIN_ROUTES_REQUIRE_DNS_ADAPTER"
        }

        val normalized = rules.map { rule ->
            WhitelistNormalizer.normalize(WhitelistManifestEntry(rule.type, rule.value, rule.reason))
                ?: throw IllegalArgumentException("WHITELIST_CIDR_INVALID")
        }.distinct()
        require(normalized.isNotEmpty()) { "WHITELIST_RULES_EMPTY" }

        val lines = configText.split("\\n").toMutableList()
        val peerSections = mutableListOf<Int>()
        var inPeer = false
        lines.forEachIndexed { index, raw ->
            val line = raw.trim()
            if (line.startsWith("[") && line.endsWith("]")) {
                inPeer = line.equals("[Peer]", ignoreCase = true)
                if (inPeer) peerSections += index
            }
        }
        require(peerSections.size == 1) { "AWG_CONFIG_SINGLE_PEER_REQUIRED" }

        val peerStart = peerSections.single()
        val peerEnd = (peerStart + 1 until lines.size).firstOrNull { index ->
            val line = lines[index].trim()
            line.startsWith("[") && line.endsWith("]")
        } ?: lines.size
        val allowedLines = (peerStart + 1 until peerEnd).filter { index ->
            lines[index].substringBefore('#').trim().substringBefore('=').trim()
                .equals("AllowedIPs", ignoreCase = true)
        }
        require(allowedLines.size == 1) { "AWG_ALLOWEDIPS_ENTRY_AMBIGUOUS" }
        val allowedIndex = allowedLines.single()
        val originalLine = lines[allowedIndex]
        val valuePart = originalLine.substringBefore('#')
        val comment = originalLine.substringAfter('#', "").let { if (originalLine.contains('#')) " #$it" else "" }
        val equalsIndex = valuePart.indexOf('=')
        require(equalsIndex >= 0) { "AWG_ALLOWEDIPS_ENTRY_INVALID" }
        val existingRaw = valuePart.substring(equalsIndex + 1).split(',').map { it.trim() }.filter { it.isNotEmpty() }
        require(existingRaw.isNotEmpty()) { "AWG_ALLOWEDIPS_EMPTY" }
        val existing = existingRaw.map { raw ->
            WhitelistNormalizer.normalizeCidr(raw) ?: throw IllegalArgumentException("AWG_ALLOWEDIPS_CIDR_INVALID")
        }
        val existingSet = existing.toSet()
        val added = normalized.filterNot { it in existingSet }
        val unchanged = normalized.filter { it in existingSet }
        if (added.isNotEmpty()) {
            val prefix = valuePart.substring(0, equalsIndex + 1)
            val spacing = valuePart.substring(equalsIndex + 1).takeWhile { it.isWhitespace() }
            val merged = (existingRaw + added).distinct().joinToString(", ")
            lines[allowedIndex] = prefix + spacing + merged + comment
        }
        Plan(lines.joinToString("\\n"), added, unchanged)
    }
}
