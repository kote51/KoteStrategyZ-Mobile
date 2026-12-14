package com.kotestrategyz.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import com.kotestrategyz.core.ConnectionRecoveryPolicy
import com.kotestrategyz.core.RecoveryAction
import com.kotestrategyz.core.RecoveryState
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
    private val recoveryPolicy = ConnectionRecoveryPolicy(maxRetries = 5)
    private var recoveryState = RecoveryState()
    private var recoveryJob: Job? = null
    private var manualStopRequested = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        KszEventLog.record(this, "engine_service_created", details = mapOf("service" to serviceId.name))
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                manualStopRequested = false
                recoveryJob?.cancel()
                recoveryState = RecoveryState()
                KszEventLog.record(this, "engine_start_requested", details = mapOf("service" to serviceId.name))
                startEngine(intent, startId)
            }
            ACTION_REPLACE -> {
                KszEventLog.record(this, "engine_replace_requested", details = mapOf("service" to serviceId.name))
                manualStopRequested = true
                recoveryJob?.cancel()
                val profileId = intent.getStringExtra(EXTRA_PROFILE_ID).orEmpty()
                startForeground(notificationId(), notification(profileId))
                scope.launch {
                    stopEngine()
                    withContext(Dispatchers.Main) {
                        manualStopRequested = false
                        recoveryState = RecoveryState()
                        startEngine(intent, startId)
                    }
                }
            }
            ACTION_STOP -> {
                manualStopRequested = true
                recoveryJob?.cancel()
                scope.launch {
                    KszEventLog.record(this@KSZServiceEngineHost, "engine_stop_requested", details = mapOf("service" to serviceId.name))
                    stopEngine()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelfResult(startId)
                }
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
                    if (awaitSocksReadyOrStop(profileId, engineJob) && engineJob?.isActive == true) {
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
        // Pass argv directly. The string constructor reparses a shell command;
        // that parser can reject otherwise valid catalog tokens and only exposes
        // a generic native -1 to the caller. Keeping argv boundaries intact also
        // avoids quoting/escaping ambiguities in strategy parameters.
        val commandArgs = (listOf("ciadpi", "-i", "127.0.0.1", "-p", listenPort.toString()) + args)
            .map { token -> token.replace("{sni}", serviceSni()) }
            .toTypedArray()
        KszEventLog.record(
            this,
            "engine_arguments_prepared",
            details = mapOf("service" to serviceId.name, "argument_count" to commandArgs.size.toString(), "port" to listenPort.toString()),
        )

        val proxy = engine ?: return
        engineJob = scope.launch {
            val portFree = runCatching {
                java.net.ServerSocket().use { probe ->
                    probe.reuseAddress = true
                    probe.bind(InetSocketAddress("127.0.0.1", listenPort))
                }
                true
            }.getOrDefault(false)
            if (!portFree) {
                KszEventLog.record(this@KSZServiceEngineHost, "engine_port_busy", "WARN", mapOf("service" to serviceId.name, "port" to listenPort.toString()))
            }
            val startedAt = android.os.SystemClock.elapsedRealtime()
            var jniException = ""
            val result = try {
                proxy.startProxy(ByeDpiProxyCmdPreferences(commandArgs))
            } catch (error: Exception) {
                jniException = error.javaClass.simpleName
                Log.e(TAG, "$serviceId engine failed", error)
                KszEventLog.record(this@KSZServiceEngineHost, "engine_failed", "ERROR", mapOf("service" to serviceId.name, "reason" to jniException))
                -1
            }
            // ByeDpiProxy.startProxy returns a native negative code. Only the
            // explicitly documented -1001/-1002 values identify parser/listener
            // failures; other negatives must not be mislabeled as runtime exits.
            val failureCause = when {
                result == -1001 -> "native_args_rejected"
                result == -1002 && !portFree -> "native_listen_port_busy_or_unavailable"
                result == -1002 -> "native_listen_failed"
                result < 0 && jniException.isNotBlank() -> "jni_exception"
                result < 0 && !portFree -> "port_busy_or_bind_unavailable"
                result < 0 -> "native_start_failed_unclassified"
                else -> "engine_stopped"
            }
            val failureStage = when {
                result == -1001 -> "argument_parse"
                result == -1002 -> "listener_create"
                result < 0 && jniException.isNotBlank() -> "jni_start_exception"
                result < 0 -> "native_start_or_runtime"
                else -> "normal_exit"
            }
            if (result < 0) {
                KszEventLog.record(
                    this@KSZServiceEngineHost,
                    "engine_native_start_failed",
                    "WARN",
                    mapOf(
                        "service" to serviceId.name,
                        "result" to result.toString(),
                        "cause" to failureCause,
                        "stage" to failureStage,
                        "port" to listenPort.toString(),
                        "port_preflight_free" to portFree.toString(),
                        "argument_count" to commandArgs.size.toString(),
                    ),
                )
            }
            Log.i(TAG, "$serviceId engine stopped with code=$result")
            KszEventLog.record(
                this@KSZServiceEngineHost,
                "engine_exited",
                if (result == 0) "INFO" else "WARN",
                mapOf(
                    "service" to serviceId.name,
                    "result" to result.toString(),
                    "uptime_ms" to (android.os.SystemClock.elapsedRealtime() - startedAt).toString(),
                    "stage" to failureStage,
                ) + (if (result < 0) mapOf("cause" to failureCause) else emptyMap()),
            )
            withContext(Dispatchers.Main) {
                val uptimeMs = android.os.SystemClock.elapsedRealtime() - startedAt
                val shouldRecover = !manualStopRequested && activeProfileId == profileId
                if (shouldRecover) {
                    if (uptimeMs >= 60_000L) recoveryState = RecoveryState()
                    val decision = if (result == -1001) null
                        else recoveryPolicy.onFailure(recoveryState, System.currentTimeMillis())
                    if (decision != null && decision.action == RecoveryAction.RETRY_CONNECTION) {
                        recoveryState = decision.state
                        KszEventLog.record(
                            this@KSZServiceEngineHost,
                            "engine_recovery_scheduled",
                            "WARN",
                            mapOf(
                                "service" to serviceId.name,
                                "attempt" to recoveryState.consecutiveFailures.toString(),
                                "delay_ms" to decision.delayMs.toString(),
                                "cause" to failureCause,
                            ),
                        )
                        sendEngineState(profileId, false, ENGINE_RECOVERING)
                        engine = null
                        engineJob = null
                        val retryIntent = Intent(this@KSZServiceEngineHost, this@KSZServiceEngineHost.javaClass).apply {
                            action = ACTION_START
                            putExtra(EXTRA_PROFILE_ID, profileId)
                            putExtra(EXTRA_ARGS, args.toTypedArray())
                            putExtra(EXTRA_PORT, listenPort)
                        }
                        recoveryJob?.cancel()
                        recoveryJob = scope.launch {
                            delay(decision.delayMs)
                            withContext(Dispatchers.Main) {
                                if (!manualStopRequested && activeProfileId == profileId) {
                                    KszEventLog.record(
                                        this@KSZServiceEngineHost,
                                        "engine_recovery_attempt",
                                        details = mapOf(
                                            "service" to serviceId.name,
                                            "attempt" to recoveryState.consecutiveFailures.toString(),
                                        ),
                                    )
                                    startEngine(retryIntent, startId)
                                }
                            }
                        }
                    } else {
                        KszEventLog.record(
                            this@KSZServiceEngineHost,
                            "engine_recovery_exhausted",
                            "ERROR",
                            mapOf("service" to serviceId.name, "cause" to failureCause),
                        )
                        sendEngineState(profileId, false, ENGINE_RECOVERY_EXHAUSTED)
                        if (activeProfileId == profileId) activeProfileId = null
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelfResult(startId)
                    }
                } else {
                    sendEngineState(profileId, false, result)
                    if (activeProfileId == profileId) activeProfileId = null
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelfResult(startId)
                }
            }
        }
        sendEngineState(profileId, false, ENGINE_STARTING)
        scope.launch {
            if (awaitSocksReadyOrStop(profileId, engineJob) && engineJob?.isActive == true) {
                KszEventLog.record(this@KSZServiceEngineHost, "engine_ready", details = mapOf("service" to serviceId.name, "port" to listenPort.toString()))
                sendEngineState(profileId, true, ENGINE_READY)
            }
        }
    }

    private fun serviceSni(): String = when (serviceId) {
        ServiceId.YOUTUBE -> "www.youtube.com"
        ServiceId.DISCORD -> "discord.com"
        ServiceId.TELEGRAM -> "telegram.org"
        ServiceId.INSTAGRAM -> "www.instagram.com"
        ServiceId.TIKTOK -> "www.tiktok.com"
        ServiceId.X -> "x.com"
        ServiceId.FACEBOOK -> "www.facebook.com"
        ServiceId.WHATSAPP -> "web.whatsapp.com"
        ServiceId.TWITCH -> "www.twitch.tv"
        ServiceId.SPOTIFY -> "open.spotify.com"
        ServiceId.ROBLOX -> "www.roblox.com"
        ServiceId.OPENAI -> "chatgpt.com"
        ServiceId.GEMINI -> "gemini.google.com"
        ServiceId.CLAUDE -> "claude.ai"
        ServiceId.PERPLEXITY -> "www.perplexity.ai"
        ServiceId.GROK -> "grok.com"
        ServiceId.DEEPSEEK -> "chat.deepseek.com"
        ServiceId.THREADS -> "www.threads.net"
        ServiceId.LINKEDIN -> "www.linkedin.com"
        ServiceId.REDDIT -> "www.reddit.com"
        ServiceId.SNAPCHAT -> "www.snapchat.com"
        ServiceId.PINTEREST -> "www.pinterest.com"
        ServiceId.SIGNAL -> "signal.org"
        ServiceId.VIBER -> "www.viber.com"
        ServiceId.VIMEO -> "vimeo.com"
        else -> "www.google.com"
    }

    private suspend fun awaitSocksReadyOrStop(profileId: String, job: Job?): Boolean {
        val ready = waitForSocksReady(job)
        if (ready && job?.isActive == true) return true
        if (job?.isActive == true && activeProfileId == profileId && !manualStopRequested) {
            // Do not leave a live native worker without a usable SOCKS listener.
            // Its normal exit path schedules the existing bounded recovery.
            KszEventLog.record(
                this,
                "engine_readiness_timeout",
                "ERROR",
                mapOf("service" to serviceId.name, "port" to listenPort.toString(), "timeout_ms" to READINESS_TIMEOUT_MS.toString()),
            )
            runCatching { engine?.stopProxy() }
        } else {
            KszEventLog.record(this, "engine_socks_not_ready", "WARN", mapOf("service" to serviceId.name, "port" to listenPort.toString()))
        }
        return false
    }

    private suspend fun waitForSocksReady(job: Job?): Boolean {
        if (job == null) return false
        val deadline = android.os.SystemClock.elapsedRealtime() + READINESS_TIMEOUT_MS
        while (job.isActive) {
            val remaining = deadline - android.os.SystemClock.elapsedRealtime()
            if (remaining <= 0L) return false
            val timeoutMs = minOf(150L, remaining).toInt().coerceAtLeast(1)
            val ready = runCatching {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress("127.0.0.1", listenPort), timeoutMs)
                    socket.soTimeout = timeoutMs
                    socket.getOutputStream().write(byteArrayOf(0x05, 0x01, 0x00))
                    socket.getOutputStream().flush()
                    val input = socket.getInputStream()
                    input.read() == 0x05 && input.read() == 0x00
                }
            }.getOrDefault(false)
            if (ready) return true
            val pauseMs = minOf(100L, deadline - android.os.SystemClock.elapsedRealtime())
            if (pauseMs > 0L) delay(pauseMs)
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
        manualStopRequested = true
        recoveryJob?.cancel()
        val cleanup = scope.launch { stopEngine() }
        recoveryJob?.cancel()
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
        const val ENGINE_RECOVERING = -102
        const val ENGINE_RECOVERY_EXHAUSTED = -103
        private const val READINESS_TIMEOUT_MS = 10_000L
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

class KSZInstagramEngineService : KSZServiceEngineHost() {
    override val serviceId = ServiceId.INSTAGRAM
    override val listenPort = 18104
}

class KSZTiktokEngineService : KSZServiceEngineHost() {
    override val serviceId = ServiceId.TIKTOK
    override val listenPort = 18105
}

class KSZXEngineService : KSZServiceEngineHost() {
    override val serviceId = ServiceId.X
    override val listenPort = 18106
}

class KSZFacebookEngineService : KSZServiceEngineHost() {
    override val serviceId = ServiceId.FACEBOOK
    override val listenPort = 18107
}

class KSZWhatsappEngineService : KSZServiceEngineHost() {
    override val serviceId = ServiceId.WHATSAPP
    override val listenPort = 18108
}

class KSZTwitchEngineService : KSZServiceEngineHost() {
    override val serviceId = ServiceId.TWITCH
    override val listenPort = 18109
}

class KSZSpotifyEngineService : KSZServiceEngineHost() {
    override val serviceId = ServiceId.SPOTIFY
    override val listenPort = 18110
}

class KSZRobloxEngineService : KSZServiceEngineHost() {
    override val serviceId = ServiceId.ROBLOX
    override val listenPort = 18111
}

class KSZOpenaiEngineService : KSZServiceEngineHost() {
    override val serviceId = ServiceId.OPENAI
    override val listenPort = 18112
}

class KSZGeminiEngineService : KSZServiceEngineHost() {
    override val serviceId = ServiceId.GEMINI
    override val listenPort = 18113
}

class KSZClaudeEngineService : KSZServiceEngineHost() {
    override val serviceId = ServiceId.CLAUDE
    override val listenPort = 18114
}

class KSZPerplexityEngineService : KSZServiceEngineHost() {
    override val serviceId = ServiceId.PERPLEXITY
    override val listenPort = 18115
}

class KSZGrokEngineService : KSZServiceEngineHost() {
    override val serviceId = ServiceId.GROK
    override val listenPort = 18116
}

class KSZDeepseekEngineService : KSZServiceEngineHost() {
    override val serviceId = ServiceId.DEEPSEEK
    override val listenPort = 18117
}

class KSZThreadsEngineService : KSZServiceEngineHost() {
    override val serviceId = ServiceId.THREADS
    override val listenPort = 18118
}

class KSZLinkedinEngineService : KSZServiceEngineHost() {
    override val serviceId = ServiceId.LINKEDIN
    override val listenPort = 18119
}

class KSZRedditEngineService : KSZServiceEngineHost() {
    override val serviceId = ServiceId.REDDIT
    override val listenPort = 18120
}

class KSZSnapchatEngineService : KSZServiceEngineHost() {
    override val serviceId = ServiceId.SNAPCHAT
    override val listenPort = 18121
}

class KSZPinterestEngineService : KSZServiceEngineHost() {
    override val serviceId = ServiceId.PINTEREST
    override val listenPort = 18122
}

class KSZSignalEngineService : KSZServiceEngineHost() {
    override val serviceId = ServiceId.SIGNAL
    override val listenPort = 18123
}

class KSZViberEngineService : KSZServiceEngineHost() {
    override val serviceId = ServiceId.VIBER
    override val listenPort = 18124
}

class KSZVimeoEngineService : KSZServiceEngineHost() {
    override val serviceId = ServiceId.VIMEO
    override val listenPort = 18125
}
