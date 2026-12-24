package com.kotestrategyz.android

import android.content.Context

/** Native Android per-application VPN routing policy for the existing AWG VpnService. */
object AwgAppSplitRouting {
    enum class Mode { INCLUDE_ONLY, EXCLUDE_SELECTED }
    data class Policy(val mode: Mode, val packages: Set<String>)
    data class AppEntry(val label: String, val packageName: String)

    private const val PREFS = "ksz_awg_app_split_v2"
    private const val MAX_PACKAGES = 4096
    private val packagePattern = Regex("^[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+$")

    fun load(context: Context): Policy? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val mode = when (prefs.getString("mode", null)) { "include" -> Mode.INCLUDE_ONLY; "exclude" -> Mode.EXCLUDE_SELECTED; else -> return null }
        val packages = prefs.getStringSet("packages", emptySet()).orEmpty().toSet()
        if (packages.isEmpty() || packages.size > MAX_PACKAGES || packages.any { !packagePattern.matches(it) }) return null
        return Policy(mode, packages)
    }

    fun save(context: Context, policy: Policy) {
        require(policy.packages.isNotEmpty()) { "APP_SPLIT_SELECTION_EMPTY" }
        require(policy.packages.size <= MAX_PACKAGES) { "APP_SPLIT_SELECTION_TOO_LARGE" }
        require(policy.packages.all { packagePattern.matches(it) }) { "APP_SPLIT_PACKAGE_INVALID" }
        val mode = if (policy.mode == Mode.INCLUDE_ONLY) "include" else "exclude"
        check(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("mode", mode).putStringSet("packages", policy.packages.toSet()).commit()) { "APP_SPLIT_SAVE_FAILED" }
    }

    fun clear(context: Context) { context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().commit() }

    fun apply(configText: String, policy: Policy?): String {
        if (policy == null) return configText
        return com.kotestrategyz.core.AwgInterfaceConfigEditor.replaceApplicationFilter(configText, policy.mode == Mode.INCLUDE_ONLY, policy.packages)
    }

    @Suppress("DEPRECATION")
    fun installedApps(context: Context): List<AppEntry> {
        val pm = context.packageManager
        return pm.getInstalledApplications(0).asSequence()
            .filter { it.packageName != context.packageName && packagePattern.matches(it.packageName) }
            .map { info -> AppEntry(runCatching { info.loadLabel(pm).toString() }.getOrNull()?.takeIf { it.isNotBlank() } ?: info.packageName, info.packageName) }
            .distinctBy { it.packageName }
            .sortedWith(compareBy<AppEntry>({ it.label.lowercase(java.util.Locale.ROOT) }, { it.packageName }))
            .toList()
    }
}
