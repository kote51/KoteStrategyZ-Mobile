package com.kotestrategyz.android

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/**
 * Applies Android's native VpnService per-application routing to an AWG profile.
 *
 * The official AmneziaWG GoBackend reads IncludedApplications and
 * ExcludedApplications from Interface and passes them to VpnService.Builder.
 * This is app-level split tunnelling; it does not claim per-domain routing.
 */
object AwgAppSplitRouting {
    enum class Mode { INCLUDE_ONLY, EXCLUDE_SELECTED }

    data class Policy(val mode: Mode, val packages: Set<String>)
    data class AppEntry(val label: String, val packageName: String)

    private const val PREFS = "ksz_awg_app_split_v1"
    private const val MODE = "mode"
    private const val PACKAGES = "packages"
    private val packagePattern = Regex("^[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+$")

    fun load(context: Context): Policy? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val mode = when (prefs.getString(MODE, null)) {
            "include" -> Mode.INCLUDE_ONLY
            "exclude" -> Mode.EXCLUDE_SELECTED
            else -> return null
        }
        val packages = prefs.getStringSet(PACKAGES, emptySet()).orEmpty().toSet()
        if (packages.isEmpty() || packages.size > 128 || packages.any { !packagePattern.matches(it) }) {
            return null
        }
        return Policy(mode, packages)
    }

    fun save(context: Context, policy: Policy) {
        require(policy.packages.isNotEmpty()) { "APP_SPLIT_SELECTION_EMPTY" }
        require(policy.packages.size <= 128) { "APP_SPLIT_SELECTION_TOO_LARGE" }
        require(policy.packages.all { packagePattern.matches(it) }) { "APP_SPLIT_PACKAGE_INVALID" }
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val mode = if (policy.mode == Mode.INCLUDE_ONLY) "include" else "exclude"
        check(prefs.edit().putString(MODE, mode).putStringSet(PACKAGES, policy.packages.toSet()).commit()) {
            "APP_SPLIT_SAVE_FAILED"
        }
    }

    fun clear(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(MODE).remove(PACKAGES).commit()
    }

    fun apply(configText: String, policy: Policy?): String {
        if (policy == null) return configText
        require(policy.packages.isNotEmpty() && policy.packages.size <= 128) { "APP_SPLIT_SELECTION_INVALID" }
        require(policy.packages.all { packagePattern.matches(it) }) { "APP_SPLIT_PACKAGE_INVALID" }

        val newline = if (configText.contains("\r\n")) "\r\n" else "\n"
        val hadTrailingNewline = configText.endsWith("\n")
        val lines = configText.replace("\r\n", "\n").split("\n").toMutableList()
        if (hadTrailingNewline && lines.lastOrNull().isNullOrEmpty()) lines.removeAt(lines.lastIndex)

        val interfaceStart = lines.indexOfFirst { it.trim().equals("[Interface]", ignoreCase = true) }
        require(interfaceStart >= 0) { "AWG_INTERFACE_SECTION_MISSING" }
        var interfaceEnd = interfaceStart + 1
        while (interfaceEnd < lines.size && !lines[interfaceEnd].trim().startsWith("[")) interfaceEnd++

        val directive = Regex("^\\s*(IncludedApplications|ExcludedApplications)\\s*=", RegexOption.IGNORE_CASE)
        val iterator = lines.listIterator(interfaceStart + 1)
        while (iterator.nextIndex() < interfaceEnd) {
            val line = iterator.next()
            if (directive.containsMatchIn(line)) {
                iterator.remove()
                interfaceEnd--
            }
        }

        val key = if (policy.mode == Mode.INCLUDE_ONLY) "IncludedApplications" else "ExcludedApplications"
        val value = policy.packages.toSortedSet().joinToString(", ")
        lines.add(interfaceEnd, "$key = $value")
        return lines.joinToString(newline) + if (hadTrailingNewline) newline else ""
    }

    @Suppress("DEPRECATION")
    fun installedLaunchableApps(context: Context): List<AppEntry> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val pm = context.packageManager
        return pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            .asSequence()
            .mapNotNull { info ->
                val activity = info.activityInfo ?: return@mapNotNull null
                val packageName = activity.packageName ?: return@mapNotNull null
                if (packageName == context.packageName || !packagePattern.matches(packageName)) return@mapNotNull null
                val label = info.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() } ?: packageName
                AppEntry(label, packageName)
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase(java.util.Locale.ROOT) }
            .take(256)
            .toList()
    }
}
