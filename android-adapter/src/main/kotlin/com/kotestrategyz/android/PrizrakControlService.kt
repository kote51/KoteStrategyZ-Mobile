package com.kotestrategyz.android

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger

/**
 * Unprivileged app-internal IPC endpoint in the same isolated process as PrizrakVpnService.
 * Kept separate because BIND_VPN_SERVICE must remain restricted to Android system callers.
 */
// All proxy-group data and mutations are sourced from the running Mihomo Core in :prizrak.\nclass PrizrakControlService : Service() {
    private val native by lazy { PrizrakCoreNative() }

    private val controlMessenger by lazy {
        Messenger(Handler(Looper.getMainLooper()) { message ->
            val response = Message.obtain(null, message.what)
            val payload = Bundle()
            try {
                when (message.what) {
                    MSG_GET_PROXY_GROUPS -> {
                        val snapshot = native.proxyGroups() ?: "{}"
                        val failed = snapshot.contains("error")
                        KszEventLog.record(this,
                            if (failed) "prizrak_proxy_catalogue_failed" else "prizrak_proxy_catalogue_read",
                            if (failed) "ERROR" else "INFO",
                            mapOf("service" to "PrizrakCore", "result" to if (failed) "failed" else "available"))
                        payload.putString("result", snapshot)
                    }
                    MSG_SELECT_PROXY -> {
                        val group = message.data.getString("group").orEmpty()
                        val node = message.data.getString("node").orEmpty()
                        val error = native.selectProxy(group, node)
                        KszEventLog.record(this,
                            if (error == null) "prizrak_proxy_selected" else "prizrak_proxy_selection_failed",
                            if (error == null) "INFO" else "ERROR",
                            mapOf("service" to "PrizrakCore", "group" to group.take(80),
                                "node" to node.take(80), "result" to if (error == null) "selected" else "failed"))
                        payload.putString("error", error)
                    }
                    else -> payload.putString("error", "Unsupported Prizrak control request")
                }
            } catch (failure: Exception) {
                payload.putString("error", failure.message ?: failure.javaClass.simpleName)
            }
            response.data = payload
            runCatching { message.replyTo?.send(response) }
            true
        })
    }

    override fun onBind(intent: Intent?): IBinder = controlMessenger.binder

    companion object {
        const val ACTION_BIND_CONTROL = "com.kotestrategyz.android.PRIZRAK_BIND_CONTROL"
        const val MSG_GET_PROXY_GROUPS = 7310
        const val MSG_SELECT_PROXY = 7311
    }
}
