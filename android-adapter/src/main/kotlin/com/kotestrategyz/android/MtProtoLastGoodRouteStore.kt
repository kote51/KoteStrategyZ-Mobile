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

    fun load(context: Context?, dcId: Int): MtProtoLastGoodRoute? {
        val app = context?.applicationContext ?: return null
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val prefix = "dc.$dcId."
        val host = prefs.getString(prefix + "host", null).orEmpty()
        val ip = prefs.getString(prefix + "ip", null).orEmpty()
        val transport = prefs.getString(prefix + "transport", null).orEmpty()
        val savedAt = prefs.getLong(prefix + "time", 0L)
        val age = System.currentTimeMillis() - savedAt
        if (host.isBlank() || ip.isBlank() || transport.isBlank() ||
            savedAt <= 0L || age < 0L || age > TTL_MS
        ) {
            if (savedAt > 0L) remove(context, dcId)
            return null
        }
        return MtProtoLastGoodRoute(host, ip, transport, savedAt)
    }

    fun save(context: Context?, dcId: Int, host: String, ip: String, transport: String) {
        val app = context?.applicationContext ?: return
        if (host.isBlank() || ip.isBlank() || transport.isBlank()) return
        val prefix = "dc.$dcId."
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(prefix + "host", host)
            .putString(prefix + "ip", ip)
            .putString(prefix + "transport", transport)
            .putLong(prefix + "time", System.currentTimeMillis())
            .apply()
    }

    fun remove(context: Context?, dcId: Int) {
        val app = context?.applicationContext ?: return
        val prefix = "dc.$dcId."
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(prefix + "host")
            .remove(prefix + "ip")
            .remove(prefix + "transport")
            .remove(prefix + "time")
            .apply()
    }

    fun clearAll(context: Context?) {
        val app = context?.applicationContext ?: return
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }
}
