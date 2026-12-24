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

        val lines = configText.split("\n").toMutableList()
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
            normalizeAllowedCidr(raw) ?: throw IllegalArgumentException("AWG_ALLOWEDIPS_CIDR_INVALID")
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
        Plan(lines.joinToString("\n"), added, unchanged)
    }

    /**
     * Checks a literal IP probe target against the single peer's AllowedIPs.
     * Hostnames are deliberately rejected: resolving them outside the candidate
     * tunnel could validate the wrong route.
     */
    fun isProbeTargetCovered(configText: String, target: String): Result<Boolean> = runCatching {
        require(configText.isNotBlank() && configText.length <= MAX_CONFIG_CHARS) {
            "AWG_CONFIG_SIZE_INVALID"
        }
        val literal = target.trim()
        require(literal.isNotEmpty() && literal.matches(Regex("[0-9a-fA-F:.]+"))) {
            "AWG_PROBE_TARGET_MUST_BE_LITERAL_IP"
        }
        if (literal.contains('.')) {
            require(!literal.contains(':')) { "AWG_PROBE_TARGET_INVALID" }
            val octets = literal.split('.')
            require(octets.size == 4 && octets.all { part ->
                part.isNotEmpty() && part.length <= 3 && part.all(Char::isDigit) &&
                    part.toIntOrNull()?.let { it in 0..255 } == true
            }) { "AWG_PROBE_TARGET_INVALID" }
        } else {
            require(literal.contains(':')) { "AWG_PROBE_TARGET_INVALID" }
        }
        val address = java.net.InetAddress.getByName(literal)
        require(
            (address is java.net.Inet4Address && literal.contains('.')) ||
                (address is java.net.Inet6Address && literal.contains(':'))
        ) { "AWG_PROBE_TARGET_INVALID" }

        val lines = configText.split("\n")
        var inPeer = false
        var peerCount = 0
        val allowedValues = mutableListOf<String>()
        var allowedEntryCount = 0
        lines.forEach { raw ->
            val line = raw.trim()
            if (line.startsWith("[") && line.endsWith("]")) {
                inPeer = line.equals("[Peer]", ignoreCase = true)
                if (inPeer) peerCount++
            } else if (inPeer) {
                val keyValue = line.substringBefore('#')
                if (keyValue.substringBefore('=').trim().equals("AllowedIPs", ignoreCase = true)) {
                    allowedEntryCount++
                    require(keyValue.contains('=')) { "AWG_ALLOWEDIPS_ENTRY_INVALID" }
                    allowedValues += keyValue.substringAfter('=').split(',').map { it.trim() }.filter { it.isNotEmpty() }
                }
            }
        }
        require(peerCount == 1) { "AWG_CONFIG_SINGLE_PEER_REQUIRED" }
        require(allowedEntryCount == 1) { "AWG_ALLOWEDIPS_ENTRY_AMBIGUOUS" }
        require(allowedValues.isNotEmpty()) { "AWG_ALLOWEDIPS_ENTRY_MISSING" }
        val targetBytes = address.address
        allowedValues.any { cidr ->
            val normalizedCidr = normalizeAllowedCidr(cidr)
                ?: throw IllegalArgumentException("AWG_ALLOWEDIPS_CIDR_INVALID")
            val networkText = normalizedCidr.substringBefore('/')
            val prefix = normalizedCidr.substringAfter('/').toInt()
            val network = java.net.InetAddress.getByName(networkText).address
            if (network.size != targetBytes.size) false
            else {
                val fullBytes = prefix / 8
                val remainingBits = prefix % 8
                (0 until fullBytes).all { network[it] == targetBytes[it] } &&
                    (remainingBits == 0 ||
                        ((network[fullBytes].toInt() xor targetBytes[fullBytes].toInt()) and
                            (0xff shl (8 - remainingBits))) == 0)
            }
        }
    }


    /**
     * Existing WireGuard AllowedIPs may legitimately contain default routes.
     * Feed normalization rejects /0, but that restriction must not invalidate
     * an already configured full-tunnel profile.
     */
    private fun normalizeAllowedCidr(raw: String): String? = runCatching {
        val parts = raw.trim().split('/')
        require(parts.size == 2) { "AWG_ALLOWEDIPS_CIDR_INVALID" }
        val literal = parts[0]
        require(literal.matches(Regex("[0-9a-fA-F:.]+"))) { "AWG_ALLOWEDIPS_CIDR_INVALID" }
        if (literal.contains('.')) {
            val octets = literal.split('.')
            require(octets.size == 4 && octets.all { part ->
                part.isNotEmpty() && part.length <= 3 && part.all(Char::isDigit) &&
                    part.toIntOrNull()?.let { it in 0..255 } == true
            }) { "AWG_ALLOWEDIPS_CIDR_INVALID" }
        } else {
            require(literal.contains(':')) { "AWG_ALLOWEDIPS_CIDR_INVALID" }
        }
        val address = java.net.InetAddress.getByName(literal)
        require(
            (address is java.net.Inet4Address && literal.contains('.')) ||
                (address is java.net.Inet6Address && literal.contains(':'))
        ) { "AWG_ALLOWEDIPS_CIDR_INVALID" }
        val prefix = parts[1].toIntOrNull()
            ?: throw IllegalArgumentException("AWG_ALLOWEDIPS_CIDR_INVALID")
        val bytes = address.address
        require(prefix in 0..(bytes.size * 8)) { "AWG_ALLOWEDIPS_CIDR_INVALID" }
        val network = bytes.copyOf()
        for (index in network.indices) {
            val bits = prefix - index * 8
            val mask = when {
                bits >= 8 -> 0xff
                bits <= 0 -> 0
                else -> (0xff shl (8 - bits)) and 0xff
            }
            network[index] = (network[index].toInt() and mask).toByte()
        }
        "${java.net.InetAddress.getByAddress(network).hostAddress}/$prefix"
    }.getOrNull()

}
