package com.kotestrategyz.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.preference.PreferenceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Keeps the local MTProto relay alive while AmneziaWG owns Android's VPN slot.
 * Upstream sockets are deliberately NOT protected: Android routes them through
 * the active AWG TUN according to that profile's AllowedIPs.
 */
class AmneziaMtProtoRelayService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var relay: MtProtoProxyServer? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForeground(NOTIFICATION_ID, notification())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        scope.launch {
            if (!AmneziaWgController.isRunning()) {
                KszEventLog.record(this@AmneziaMtProtoRelayService, "mtproto_awg_relay_rejected", "WARN", mapOf("reason" to "AWG_NOT_RUNNING"))
                stopSelf()
                return@launch
            }
            runCatching {
                val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
                val secret = MtProtoSecretStore(prefs).loadOrCreate()
                val settings = MtProtoProxySettings(secretHex = secret)
                val server = MtProtoProxyServer(
                    settings = settings,
                    // Returning true permits the socket without VpnService.protect().
                    // This is intentional: the normal app route must enter the AWG TUN.
                    prepareSocket = { AmneziaWgController.isRunning() },
                    connectTimeoutMillis = 6_000,
                    eventContext = applicationContext,
                )
                server.start()
                prefs.edit().putBoolean("ksz_mtproto_proxy_running", true).putBoolean("ksz_mtproto_proxy_healthy", false).apply()
                relay = server
                KszEventLog.record(applicationContext, "mtproto_awg_relay_started", details = mapOf("port" to settings.port.toString(), "routing" to "android_vpn_awg"))
                val probe = MtProtoProxyHealthProbe.probe(settings, timeoutMillis = 12_000, context = applicationContext)
                prefs.edit().putBoolean("ksz_mtproto_proxy_healthy", probe.passed).apply()
                KszEventLog.record(
                    applicationContext,
                    if (probe.passed) "mtproto_awg_relay_verified" else "mtproto_awg_relay_probe_failed",
                    if (probe.passed) "INFO" else "WARN",
                    mapOf("duration_ms" to probe.latencyMs.toString(), "detail" to probe.detail.take(100)),
                )
                while (isActive && AmneziaWgController.isRunning()) {
                    if (relay?.isRunning() != true) {
                        runCatching { relay?.close() }
                        val replacement = MtProtoProxyServer(
                            settings = settings,
                            prepareSocket = { AmneziaWgController.isRunning() },
                            connectTimeoutMillis = 6_000,
                            eventContext = applicationContext,
                        )
                        replacement.start()
                        relay = replacement
                        KszEventLog.record(applicationContext, "mtproto_awg_relay_restarted", "WARN")
                    }
                    delay(5_000)
                }
            }.onFailure {
                KszEventLog.record(applicationContext, "mtproto_awg_relay_failed", "ERROR", mapOf("reason" to it.javaClass.simpleName))
            }
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        runCatching { relay?.close() }
        relay = null
        PreferenceManager.getDefaultSharedPreferences(applicationContext).edit()
            .putBoolean("ksz_mtproto_proxy_running", false)
            .putBoolean("ksz_mtproto_proxy_healthy", false)
            .apply()
        KszEventLog.record(applicationContext, "mtproto_awg_relay_stopped")
        scope.cancel()
        super.onDestroy()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "KSZ MTProto резерв", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun notification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(applicationInfo.icon)
            .setContentTitle("KoteStrategyZ · Telegram")
            .setContentText("MTProto работает через AmneziaWG")
            .setOngoing(true)
            .build()
    }

    companion object {
        const val ACTION_START = "com.kotestrategyz.mobile.action.START_AWG_MTPROTO_RELAY"
        private const val CHANNEL_ID = "ksz-awg-mtproto"
        private const val NOTIFICATION_ID = 51443

        fun start(context: android.content.Context) {
            val intent = Intent(context, AmneziaMtProtoRelayService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun stop(context: android.content.Context) {
            context.stopService(Intent(context, AmneziaMtProtoRelayService::class.java))
        }
    }
}
