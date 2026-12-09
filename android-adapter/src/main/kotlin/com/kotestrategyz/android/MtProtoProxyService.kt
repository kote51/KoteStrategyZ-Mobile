package com.kotestrategyz.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import java.net.Socket
import java.util.concurrent.Executors

class MtProtoProxyService : Service() {
    private val executor = Executors.newSingleThreadExecutor()
    @Volatile private var server: MtProtoProxyServer? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startProxy(startId)
            ACTION_STOP -> executor.execute {
                runCatching { server?.close() }
                server = null
                state = STATE_STOPPED
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelfResult(startId)
            }
            else -> stopSelfResult(startId)
        }
        return START_NOT_STICKY
    }

    private fun startProxy(startId: Int) {
        if (state == STATE_RUNNING || state == STATE_STARTING) return
        state = STATE_STARTING
        createChannel()
        startForeground(NOTIFICATION_ID, notification("Запуск MTProto…"))
        executor.execute {
            try {
                check(VpnProtect.isAvailable()) { "KSZ_VPN_NOT_ACTIVE" }
                val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val secret = MtProtoSecretStore(prefs).loadOrCreate()
                val settings = MtProtoProxySettings(secretHex = secret)
                val active = MtProtoProxyServer(settings, VpnProtect::protect)
                server = active
                active.start()
                check(active.isRunning()) { "MTPROTO_LISTENER_NOT_READY" }
                val probe = MtProtoProxyHealthProbe.probe(settings, timeoutMillis = 15_000)
                check(probe.passed) { "MTPROTO_RELAY_PROBE_FAILED:" + probe.detail }
                state = STATE_RUNNING
                getSystemService(NotificationManager::class.java)
                    .notify(NOTIFICATION_ID, notification("MTProto relay проверен"))
            } catch (error: Exception) {
                Log.e(TAG, "MTProto proxy startup failed", error)
                runCatching { server?.close() }
                server = null
                failure = error.message ?: error.javaClass.simpleName
                state = STATE_FAILED
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelfResult(startId)
            }
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "KSZ MTProto", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun notification(message: String): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder.setSmallIcon(applicationInfo.icon)
            .setContentTitle("KoteStrategyZ · Telegram")
            .setContentText(message)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        runCatching { server?.close() }
        server = null
        executor.shutdownNow()
        if (state != STATE_FAILED) state = STATE_STOPPED
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.kotestrategyz.mobile.action.START_MTPROTO"
        const val ACTION_STOP = "com.kotestrategyz.mobile.action.STOP_MTPROTO"
        const val STATE_STOPPED = "stopped"
        const val STATE_STARTING = "starting"
        const val STATE_RUNNING = "running"
        const val STATE_FAILED = "failed"
        const val PREFS = "ksz_mtproto"
        private const val CHANNEL_ID = "ksz_mtproto"
        private const val NOTIFICATION_ID = 5144
        private const val TAG = "KSZ-MtProto-Service"
        @Volatile var state: String = STATE_STOPPED
            private set
        @Volatile var failure: String? = null
            private set
    }
}

private object VpnProtect {
    fun isAvailable(): Boolean = io.github.dovecoteescapee.byedpi.services.ByeDpiVpnService.isActive()
    fun protect(socket: Socket): Boolean =
        io.github.dovecoteescapee.byedpi.services.ByeDpiVpnService.protectSocket(socket)
}
