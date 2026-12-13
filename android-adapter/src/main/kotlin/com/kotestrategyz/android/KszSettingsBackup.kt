package com.kotestrategyz.android

import android.content.Context
import androidx.preference.PreferenceManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * Versioned portable backup for non-secret KSZ preferences.
 * Private keys, credentials, MTProto secrets and raw VPN configs are excluded.
 */
object KszSettingsBackup {
    private const val FORMAT = "ksz-settings-backup"
    private const val VERSION = 1
    private const val MAX_CHARS = 1_048_576
    private val sensitiveKey = Regex(
        "(?i)(private.?key|preshared.?key|api.?key|access.?key|client.?secret|secret|password|token|credential|authorization|cookie|awg|mtproto|config)"
    )

    fun export(context: Context): String {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
        val values = JSONObject()
        var skippedSensitive = 0

        prefs.all.toSortedMap().forEach { (key, value) ->
            if (sensitiveKey.containsMatchIn(key)) {
                skippedSensitive++
                return@forEach
            }
            when (value) {
                is String, is Boolean, is Int, is Long, is Float -> values.put(key, value)
                is Set<*> -> if (value.all { it is String }) values.put(key, JSONArray(value.filterIsInstance<String>().sorted()))
            }
        }

        KszEventLog.record(
            context,
            "settings_backup_exported",
            details = mapOf(
                "settings_count" to values.length().toString(),
                "skipped_sensitive" to skippedSensitive.toString(),
            ),
        )

        return JSONObject()
            .put("format", FORMAT)
            .put("version", VERSION)
            .put("created_at", System.currentTimeMillis())
            .put("settings", values)
            .toString(2)
            .also { require(it.length <= MAX_CHARS) { "BACKUP_TOO_LARGE" } }
    }

    fun restore(context: Context, payload: String): Int {
        require(payload.length <= MAX_CHARS) { "BACKUP_TOO_LARGE" }
        val root = JSONObject(payload)
        require(root.optString("format") == FORMAT) { "BACKUP_FORMAT_UNSUPPORTED" }
        require(root.optInt("version", -1) == VERSION) { "BACKUP_VERSION_UNSUPPORTED" }
        val settings = root.optJSONObject("settings") ?: error("BACKUP_SETTINGS_MISSING")
        val prefs = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
        val editor = prefs.edit()
        var restored = 0

        val keys = settings.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (!key.matches(Regex("[A-Za-z0-9_.-]{1,128}")) || sensitiveKey.containsMatchIn(key)) continue
            when (val value = settings.get(key)) {
                is String -> editor.putString(key, value)
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Double -> editor.putFloat(key, value.toFloat())
                is JSONArray -> {
                    val items = mutableSetOf<String>()
                    var valid = true
                    for (index in 0 until value.length()) {
                        val item = value.opt(index)
                        if (item !is String) {
                            valid = false
                            break
                        }
                        items.add(item)
                    }
                    if (!valid) continue
                    editor.putStringSet(key, items)
                }
                else -> continue
            }
            restored++
        }

        require(restored > 0) { "BACKUP_HAS_NO_COMPATIBLE_SETTINGS" }
        check(editor.commit()) { "BACKUP_COMMIT_FAILED" }
        KszEventLog.record(context, "settings_backup_restored", details = mapOf("settings_count" to restored.toString()))
        return restored
    }
}
