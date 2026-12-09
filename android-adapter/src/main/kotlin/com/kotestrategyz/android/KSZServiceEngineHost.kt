package com.kotestrategyz.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import com.kotestrategyz.core.ServiceId
import io.github.dovecoteescapee.byedpi.core.ByeDpiProxy
import io.github.dovecoteescapee.byedpi.core.ByeDpiProxyCmdPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Runs in a dedicated Android process. ByeDPI's native params/event-loop state
 * is process-global, so one process per service gives each engine its own
 * native globals and SOCKS listener.
 *
 * The VPN/TUN router publishes this loopback endpoint only after its SOCKS
 * handshake and a service-specific TLS/HTTP probe have both succeeded. The
 * native dispatcher, not this Android Service, selects per-flow upstreams.
 */
abstract class KSZServiceEngineHost : Service() {
    protected abstract val serviceId: ServiceId
    protected abstract val listenPort: Int

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var engine: ByeDpiProxy? = null
    private var engineJob: Job? = null
    private var activeProfileId: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        KszEventLog.record(this, "engine_service_created", details = mapOf("service" to serviceId.name))
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                KszEventLog.record(this, "engine_start_requested", details = mapOf("service" to serviceId.name))
                startEngine(intent, startId)
            }
            ACTION_REPLACE -> {
                KszEventLog.record(this, "engine_replace_requested", details = mapOf("service" to serviceId.name))
                val profileId = intent.getStringExtra(EXTRA_PROFILE_ID).orEmpty()
                startForeground(notificationId(), notification(profileId))
                scope.launch {
                    stopEngine()
                    withContext(Dispatchers.Main) { startEngine(intent, startId) }
                }
            }
            ACTION_STOP -> scope.launch {
                KszEventLog.record(this@KSZServiceEngineHost, "engine_stop_requested", details = mapOf("service" to serviceId.name))
                stopEngine()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelfResult(startId)
            }
            else -> stopSelfResult(startId)
        }
        return START_NOT_STICKY
    }

    private fun startEngine(intent: Intent, startId: Int) {
        val profileId = intent.getStringExtra(EXTRA_PROFILE_ID).orEmpty()
        if (engineJob?.isActive == true) {
            if (activeProfileId == profileId) {
                scope.launch {
                    if (waitForSocksReady(engineJob) && engineJob?.isActive == true) {
                        sendEngineState(profileId, true, ENGINE_READY)
                    }
                }
            } else {
                scope.launch {
                    stopEngine()
                    withContext(Dispatchers.Main) { startEngine(intent, startId) }
                }
            }
            return
        }
        val args = intent.getStringArrayExtra(EXTRA_ARGS)?.toList().orEmpty()
        if (profileId.isBlank() || args.isEmpty()) {
            KszEventLog.record(this, "engine_start_rejected", "WARN", mapOf("service" to serviceId.name, "reason" to "missing_profile_or_args"))
            stopSelfResult(startId)
            return
        }

        startForeground(notificationId(), notification(profileId))
        activeProfileId = profileId
        KszEventLog.record(this, "engine_starting", details = mapOf("service" to serviceId.name, "port" to listenPort.toString()))
        engine = ByeDpiProxy()
        val command = (listOf("-i", "127.0.0.1", "-p", listenPort.toString()) + args)
            .joinToString(" ") { token ->
                if (token.contains(' ') || token.contains('"')) "${token.replace("\\", "\\\\").replace("\"", "\\\"")}" else token
            }
            .replace("{sni}", serviceSni())

        val proxy = engine ?: return
        engineJob = scope.launch {
            val result = runCatching {
                proxy.startProxy(ByeDpiProxyCmdPreferences(command))
            }.getOrElse {
                Log.e(TAG, "$serviceId engine failed", it)
                KszEventLog.record(this@KSZServiceEngineHost, "engine_failed", "ERROR", mapOf("service" to serviceId.name, "reason" to it.javaClass.simpleName))
                -1
            }
            Log.i(TAG, "$serviceId engine stopped with code=$result")
            KszEventLog.record(this@KSZServiceEngineHost, "engine_exited", if (result == 0) "INFO" else "WARN", mapOf("service" to serviceId.name, "result" to result.toString()))
            withContext(Dispatchers.Main) {
                sendEngineState(profileId, false, result)
                if (activeProfileId == profileId) activeProfileId = null
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelfResult(startId)
            }
        }
        sendEngineState(profileId, false, ENGINE_STARTING)
        scope.launch {
            val ready = waitForSocksReady(engineJob)
            if (ready && engineJob?.isActive == true) {
                KszEventLog.record(this@KSZServiceEngineHost, "engine_ready", details = mapOf("service" to serviceId.name, "port" to listenPort.toString()))
                sendEngineState(profileId, true, ENGINE_READY)
            } else {
                KszEventLog.record(this@KSZServiceEngineHost, "engine_socks_not_ready", "WARN", mapOf("service" to serviceId.name, "port" to listenPort.toString()))
            }
        }
    }

    private fun serviceSni(): String = when (serviceId) {
        ServiceId.YOUTUBE -> "www.youtube.com"
        ServiceId.DISCORD -> "discord.com"
        ServiceId.TELEGRAM -> "telegram.org"
        else -> "www.google.com"
    }

    private suspend fun waitForSocksReady(job: Job?): Boolean {
        if (job == null) return false
        repeat(100) {
            if (!job.isActive) return false
            val ready = runCatching {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress("127.0.0.1", listenPort), 250)
                    socket.soTimeout = 250
                    socket.getOutputStream().write(byteArrayOf(0x05, 0x01, 0x00))
                    socket.getOutputStream().flush()
                    val input = socket.getInputStream()
                    input.read() == 0x05 && input.read() == 0x00
                }
            }.getOrDefault(false)
            if (ready) return true
            delay(100)
        }
        return false
    }

    private suspend fun stopEngine() {
        val stoppedProfileId = activeProfileId
        val active = engine
        if (active != null && engineJob?.isActive == true) {
            runCatching { active.stopProxy() }
            runCatching { engineJob?.join() }
        }
        engineJob = null
        engine = null
        activeProfileId = null
        if (stoppedProfileId != null) {
            KszEventLog.record(this, "engine_stopped", details = mapOf("service" to serviceId.name))
            sendEngineState(stoppedProfileId, false, ENGINE_STOPPED)
        }
    }

    private fun sendEngineState(profileId: String, running: Boolean, code: Int) {
        sendBroadcast(Intent(ACTION_STATE).setPackage(packageName).apply {
            putExtra(EXTRA_SERVICE, serviceId.name)
            putExtra(EXTRA_PROFILE_ID, profileId)
            putExtra(EXTRA_PORT, listenPort)
            putExtra(EXTRA_RUNNING, running)
            putExtra(EXTRA_RESULT_CODE, code)
        })
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "KSZ service engines", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun notification(profileId: String): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(applicationInfo.icon)
            .setContentTitle("KoteStrategyZ · ${serviceId.name}")
            .setContentText("Движок запущен · $profileId")
            .setOngoing(true)
            .build()
    }

    private fun notificationId(): Int = 5100 + serviceId.ordinal

    override fun onDestroy() {
        val cleanup = scope.launch { stopEngine() }
        cleanup.invokeOnCompletion { scope.cancel() }
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.kotestrategyz.mobile.action.START_SERVICE_ENGINE"
        const val ACTION_STOP = "com.kotestrategyz.mobile.action.STOP_SERVICE_ENGINE"
        const val ACTION_REPLACE = "com.kotestrategyz.mobile.action.REPLACE_SERVICE_ENGINE"
        const val ACTION_STATE = "com.kotestrategyz.mobile.action.SERVICE_ENGINE_STATE"
        const val EXTRA_PROFILE_ID = "ksz_engine_profile_id"
        const val EXTRA_ARGS = "ksz_engine_args"
        const val EXTRA_SERVICE = "ksz_engine_service"
        const val EXTRA_PORT = "ksz_engine_port"
        const val EXTRA_RUNNING = "ksz_engine_running"
        const val EXTRA_RESULT_CODE = "ksz_engine_result"
        private const val CHANNEL_ID = "ksz_service_engines"
        private const val TAG = "KSZServiceEngine"
        const val ENGINE_STARTING = -100
        const val ENGINE_READY = 0
        const val ENGINE_STOPPED = -101
    }
}

class KSZYoutubeEngineService : KSZServiceEngineHost() {
    override val serviceId = ServiceId.YOUTUBE
    override val listenPort = 18101
}

class KSZDiscordEngineService : KSZServiceEngineHost() {
    override val serviceId = ServiceId.DISCORD
    override val listenPort = 18102
}

class KSZTelegramEngineService : KSZServiceEngineHost() {
    override val serviceId = ServiceId.TELEGRAM
    override val listenPort = 18103
}
