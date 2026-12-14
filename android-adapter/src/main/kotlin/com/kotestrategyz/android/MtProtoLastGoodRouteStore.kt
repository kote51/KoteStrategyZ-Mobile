package com.kotestrategyz.android

import android.content.Context

internal data class MtProtoLastGoodRoute(
    val host: String,
    val ip: String,
    val transport: String,
    val savedAtMillis: Long,
)

/** Persistent per-DC WSS route cache. Entries expire after ten minutes. */
internal object MtProtoLastGoodRouteStore {
    private const val PREFS = "ksz_mtproto_last_good_routes"
    const val TTL_MS = 10 * 60 * 1000L
    private val lock = Any()

    fun load(context: Context?, dcId: Int): MtProtoLastGoodRoute? {
        val app = context?.applicationContext ?: return null
        if (dcId !in 1..5) return null
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        synchronized(lock) {
            prune(prefs, System.currentTimeMillis())
            val prefix = "dc.$dcId."
            val host = prefs.getString(prefix + "host", null).orEmpty()
            val ip = prefs.getString(prefix + "ip", null).orEmpty()
            val transport = prefs.getString(prefix + "transport", null).orEmpty()
            val savedAt = prefs.getLong(prefix + "time", 0L)
            if (host.isBlank() || ip.isBlank() || transport != "wss" ||
                savedAt <= 0L || System.currentTimeMillis() - savedAt !in 0..TTL_MS
            ) {
                removeLocked(prefs, dcId)
                return null
            }
            return MtProtoLastGoodRoute(host, ip, transport, savedAt)
        }
    }

    fun save(context: Context?, dcId: Int, host: String, ip: String, transport: String) {
        val app = context?.applicationContext ?: return
        if (dcId !in 1..5 || host.isBlank() || host.length > 253 ||
            ip.isBlank() || ip.length > 64 || transport != "wss"
        ) return
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        synchronized(lock) {
            prune(prefs, System.currentTimeMillis())
            val prefix = "dc.$dcId."
            prefs.edit()
                .putString(prefix + "host", host)
                .putString(prefix + "ip", ip)
                .putString(prefix + "transport", transport)
                .putLong(prefix + "time", System.currentTimeMillis())
                .apply()
        }
    }

    fun remove(context: Context?, dcId: Int) {
        val app = context?.applicationContext ?: return
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        synchronized(lock) { removeLocked(prefs, dcId) }
    }

    fun clearAll(context: Context?) {
        val app = context?.applicationContext ?: return
        synchronized(lock) {
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
        }
    }

    /** The dedicated preferences file may contain only five small DC entries. */
    private fun prune(prefs: android.content.SharedPreferences, now: Long) {
        val dcIds = prefs.all.keys.mapNotNull { key ->
            if (!key.startsWith("dc.")) null else key.removePrefix("dc.").substringBefore('.').toIntOrNull()
        }.toSet()
        dcIds.forEach { dcId ->
            val savedAt = runCatching { prefs.getLong("dc.$dcId.time", 0L) }.getOrDefault(0L)
            if (dcId !in 1..5 || savedAt <= 0L || now - savedAt !in 0..TTL_MS) {
                removeLocked(prefs, dcId)
            }
        }
    }

    private fun removeLocked(prefs: android.content.SharedPreferences, dcId: Int) {
        val prefix = "dc.$dcId."
        prefs.edit()
            .remove(prefix + "host")
            .remove(prefix + "ip")
            .remove(prefix + "transport")
            .remove(prefix + "time")
            .apply()
    }
}
