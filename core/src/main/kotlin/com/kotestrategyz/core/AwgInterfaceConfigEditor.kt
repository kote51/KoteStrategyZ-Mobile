package com.kotestrategyz.core

/**
 * Pure, bounded editor for Android AmneziaWG [Interface] directives.
 *
 * It preserves all peer sections and unrelated profile settings. Runtime app
 * and DNS policies are applied to a copy; callers keep the imported profile.
 */
object AwgInterfaceConfigEditor {
    private val packagePattern = Regex("^[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+$")

    fun replaceApplicationFilter(
        configText: String,
        includeOnly: Boolean,
        packages: Set<String>,
    ): String {
        require(packages.isNotEmpty()) { "APP_SPLIT_SELECTION_EMPTY" }
        require(packages.size <= 128) { "APP_SPLIT_SELECTION_TOO_LARGE" }
        require(packages.all { packagePattern.matches(it) }) { "APP_SPLIT_PACKAGE_INVALID" }
        val key = if (includeOnly) "IncludedApplications" else "ExcludedApplications"
        return replaceInterfaceDirectives(
            configText = configText,
            keysToReplace = setOf("IncludedApplications", "ExcludedApplications"),
            replacementKey = key,
            replacementValue = packages.toSortedSet().joinToString(", "),
        )
    }

    fun replaceDnsServers(configText: String, servers: List<String>): String {
        val unique = servers.distinct()
        require(unique.isNotEmpty() && unique.size <= 4) { "DNS_PROVIDER_ENDPOINT_COUNT_INVALID" }
        require(unique.all(::isIpv4Literal)) { "DNS_PROVIDER_ENDPOINTS_INVALID" }
        return replaceInterfaceDirectives(
            configText = configText,
            keysToReplace = setOf("DNS"),
            replacementKey = "DNS",
            replacementValue = unique.joinToString(", "),
        )
    }

    private fun replaceInterfaceDirectives(
        configText: String,
        keysToReplace: Set<String>,
        replacementKey: String,
        replacementValue: String,
    ): String {
        require(configText.isNotBlank()) { "AWG_CONFIG_EMPTY" }
        require(replacementValue.isNotBlank() && replacementValue.none { it == '\n' || it == '\r' }) {
            "AWG_INTERFACE_VALUE_INVALID"
        }
        val newline = if (configText.contains("\r\n")) "\r\n" else "\n"
        val normalized = configText.replace("\r\n", "\n")
        val trailingNewlines = normalized.takeLastWhile { it == '\n' }.length
        val body = normalized.dropLast(trailingNewlines)
        val lines = body.split("\n").toMutableList()

        val interfaceStart = lines.indexOfFirst { it.trim().equals("[Interface]", ignoreCase = true) }
        require(interfaceStart >= 0) { "AWG_INTERFACE_SECTION_MISSING" }
        var interfaceEnd = interfaceStart + 1
        while (interfaceEnd < lines.size) {
            val candidate = lines[interfaceEnd].trim()
            if (candidate.startsWith("[") && candidate.endsWith("]")) break
            interfaceEnd++
        }

        val keyPattern = keysToReplace.joinToString("|") { Regex.escape(it) }
        val directive = Regex("^\\s*(?:$keyPattern)\\s*=", RegexOption.IGNORE_CASE)
        val iterator = lines.listIterator(interfaceStart + 1)
        while (iterator.nextIndex() < interfaceEnd) {
            if (directive.containsMatchIn(iterator.next())) {
                iterator.remove()
                interfaceEnd--
            }
        }
        lines.add(interfaceEnd, "$replacementKey = $replacementValue")
        return lines.joinToString(newline) + newline.repeat(trailingNewlines)
    }

    private fun isIpv4Literal(value: String): Boolean {
        val octets = value.split('.')
        if (octets.size != 4) return false
        return octets.all { octet ->
            octet.isNotEmpty() && octet.all { it.isDigit() } &&
                octet.toIntOrNull()?.let { it in 0..255 } == true
        }
    }
}
