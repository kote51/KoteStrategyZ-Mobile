package com.kotestrategyz.core

/** Bounded editor for Android VpnService per-application routing directives. */
object AwgInterfaceConfigEditor {
    private val packagePattern = Regex("^[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+$")

    fun replaceApplicationFilter(configText: String, includeOnly: Boolean, packages: Set<String>): String {
        require(packages.isNotEmpty()) { "APP_SPLIT_SELECTION_EMPTY" }
        require(packages.size <= 4096) { "APP_SPLIT_SELECTION_TOO_LARGE" }
        require(packages.all { packagePattern.matches(it) }) { "APP_SPLIT_PACKAGE_INVALID" }
        val key = if (includeOnly) "IncludedApplications" else "ExcludedApplications"
        return replaceInterfaceDirectives(configText, setOf("IncludedApplications", "ExcludedApplications"), key, packages.toSortedSet().joinToString(", "))
    }

    private fun replaceInterfaceDirectives(configText: String, keysToReplace: Set<String>, replacementKey: String, replacementValue: String): String {
        require(configText.isNotBlank()) { "AWG_CONFIG_EMPTY" }
        val newline = if (configText.contains("\r\n")) "\r\n" else "\n"
        val normalized = configText.replace("\r\n", "\n")
        val trailing = normalized.takeLastWhile { it == '\n' }.length
        val lines = normalized.dropLast(trailing).split("\n").toMutableList()
        val start = lines.indexOfFirst { it.trim().equals("[Interface]", ignoreCase = true) }
        require(start >= 0) { "AWG_INTERFACE_SECTION_MISSING" }
        var end = start + 1
        while (end < lines.size && !lines[end].trim().let { it.startsWith("[") && it.endsWith("]") }) end++
        val keyPattern = keysToReplace.joinToString("|") { Regex.escape(it) }
        val directive = Regex("^\\s*(?:" + keyPattern + ")\\s*=", RegexOption.IGNORE_CASE)
        val iterator = lines.listIterator(start + 1)
        while (iterator.nextIndex() < end) { if (directive.containsMatchIn(iterator.next())) { iterator.remove(); end-- } }
        lines.add(end, replacementKey + " = " + replacementValue)
        return lines.joinToString(newline) + newline.repeat(trailing)
    }
}
