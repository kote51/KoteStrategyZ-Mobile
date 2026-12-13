package com.kotestrategyz.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import com.kotestrategyz.core.ServiceId
import com.kotestrategyz.core.ProbeResult
import com.kotestrategyz.core.StrategyProfile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Starts/stops the three native ByeDPI workers. Each component is declared
 * with a distinct android:process in the generated upstream manifest.
 *
 * Only workers that pass a service-specific HTTPS probe are published to the
 * native TUN dispatcher. Missing or unhealthy services keep the shared route.
 */
object KSZServiceEngineManager {
    /** Starts all requested workers and returns only endpoints that pass a real service TLS/HTTP probe. */
    suspend fun startAndVerify(
        context: Context,
        profiles: Map<ServiceId, StrategyProfile>,
        timeoutMillis: Long = 45_000,
    ): Map<ServiceId, Int> {
        require(timeoutMillis > 0)
        require(profiles.isNotEmpty())
        require(profiles.all { (service, profile) -> service == profile.service && service in targets })

        val pending = profiles.mapValues { CompletableDeferred<EngineState>() }.toMutableMap()
        val receiver = registerStateReceiver(context) { state ->
            val profile = profiles[state.service] ?: return@registerStateReceiver
            if (state.profileId != profile.id) return@registerStateReceiver
            val gate = pending[state.service] ?: return@registerStateReceiver
            when {
                state.running && state.resultCode == KSZServiceEngineHost.ENGINE_READY -> gate.complete(state)
                !state.running &&
                    state.resultCode != KSZServiceEngineHost.ENGINE_STARTING &&
                    state.resultCode != KSZServiceEngineHost.ENGINE_RECOVERING ->
                    gate.completeExceptionally(IllegalStateException("ENGINE_START_FAILED:${state.service}:${state.resultCode}"))
            }
        }

        try {
            // Start workers independently. One service failing to launch must not
            // tear down healthy workers for the other services.
            val launched = profiles.mapValues { (_, profile) -> start(context, profile) }
            launched.forEach { (service, ok) -> KszEventLog.record(context, "engine_launch_dispatched", if (ok) "INFO" else "ERROR", mapOf("service" to service.name, "result" to ok.toString())) }

            // Await readiness and verify each service concurrently. The previous
            // sequential loop could spend up to timeoutMillis per worker and then
            // perform several blocking TLS/MTProto probes one after another.
            val verified = coroutineScope {
                profiles.map { (service, profile) ->
                    async {
                        if (launched[service] != true) {
                            KszEventLog.record(context, "engine_launch_failed", "ERROR", mapOf("service" to service.name, "reason" to "start_service_rejected"))
                            stop(context, service)
                            return@async null
                        }
                        val state = runCatching {
                            withTimeoutOrNull(timeoutMillis) { pending.getValue(service).await() }
                        }.getOrNull()
                        if (state == null) {
                            KszEventLog.record(context, "engine_ready_timeout", "ERROR", mapOf("service" to service.name, "reason" to "timeout_or_worker_exit"))
                            stop(context, service)
                            return@async null
                        }
                        val probe = probeWithRetry(
                            context = context,
                            service = service,
                            profileId = profile.id,
                            proxyPort = state.port,
                            timeoutMillis = 2_500,
                            maxAttempts = 1,
                        )
                        if (probe.passed) {
                            KszEventLog.record(context, "engine_route_verified", details = mapOf("service" to service.name, "port" to state.port.toString()))
                            service to state.port
                        } else {
                            KszEventLog.record(
                                context,
                                "engine_route_probe_failed",
                                "ERROR",
                                mapOf(
                                    "service" to service.name,
                                    "reason" to "service_probe_failed",
                                    "probe_detail" to (probe.detail ?: "NO_DETAIL").take(160),
                                    "latency_ms" to probe.latencyMs.toString(),
                                ),
                            )
                            stop(context, service)
                            null
                        }
                    }
                }.awaitAll().filterNotNull().toMap(LinkedHashMap())
            }
            return verified
        } finally {
            unregisterStateReceiver(context, receiver)
        }
    }

    /** Replaces one service worker profile and verifies the new route before accepting it. */
    suspend fun applyAndVerify(
        context: Context,
        profile: StrategyProfile,
        timeoutMillis: Long = 45_000,
        stopOnFailure: Boolean = true,
    ): Boolean {
        require(timeoutMillis > 0)
        val target = targets[profile.service] ?: return false
        if (profile.engineArgs.isEmpty()) return false

        val ready = CompletableDeferred<EngineState>()
        val receiver = registerStateReceiver(context) { state ->
            if (state.service != profile.service || state.profileId != profile.id) return@registerStateReceiver
            when {
                state.running && state.resultCode == KSZServiceEngineHost.ENGINE_READY -> ready.complete(state)
                !state.running &&
                    state.resultCode != KSZServiceEngineHost.ENGINE_STARTING &&
                    state.resultCode != KSZServiceEngineHost.ENGINE_RECOVERING ->
                    ready.completeExceptionally(IllegalStateException("ENGINE_REPLACE_FAILED:${state.service}:${state.resultCode}"))
            }
        }
        try {
            val intent = engineIntent(context, profile, KSZServiceEngineHost.ACTION_REPLACE, target)
            val started = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
                else context.startService(intent)
                true
            }.getOrDefault(false)
            if (!started) {
                KszEventLog.record(context, "strategy_apply_start_failed", "ERROR", mapOf("service" to profile.service.name, "reason" to "start_service_rejected"))
                return false
            }

            val state = runCatching { withTimeoutOrNull(timeoutMillis) { ready.await() } }.getOrNull()
            if (state == null) {
                KszEventLog.record(context, "strategy_apply_timeout", "ERROR", mapOf("service" to profile.service.name, "reason" to "timeout_or_worker_exit"))
                if (stopOnFailure) stop(context, profile.service)
                return false
            }
            val probe = probeWithRetry(
                context = context,
                service = profile.service,
                profileId = profile.id,
                proxyPort = state.port,
                timeoutMillis = 8_000,
            )
            if (!probe.passed) {
                KszEventLog.record(
                    context,
                    "strategy_apply_probe_failed",
                    "ERROR",
                    mapOf(
                        "service" to profile.service.name,
                        "reason" to "service_probe_failed",
                        "probe_detail" to (probe.detail ?: "NO_DETAIL").take(160),
                        "latency_ms" to probe.latencyMs.toString(),
                    ),
                )
                if (stopOnFailure) stop(context, profile.service)
                return false
            }
            KszEventLog.record(context, "strategy_apply_verified", details = mapOf("service" to profile.service.name, "port" to state.port.toString()))
            return true
        } finally {
            unregisterStateReceiver(context, receiver)
        }
    }

    private suspend fun probeWithRetry(
        context: Context,
        service: ServiceId,
        profileId: String,
        proxyPort: Int,
        timeoutMillis: Int,
        maxAttempts: Int = 3,
    ): ProbeResult {
        require(maxAttempts > 0)
        var lastResult: ProbeResult? = null
        repeat(maxAttempts) { index ->
            val attempt = index + 1
            val result = withContext(Dispatchers.IO) {
                Socks5ServiceProbe.probe(
                    service = service,
                    profileId = profileId,
                    proxyHost = "127.0.0.1",
                    proxyPort = proxyPort,
                    timeoutMillis = timeoutMillis,
                )
            }
            if (result.passed) return result
            lastResult = result
            KszEventLog.record(
                context,
                "engine_route_probe_retry",
                "WARN",
                mapOf(
                    "service" to service.name,
                    "attempt" to attempt.toString(),
                    "max_attempts" to maxAttempts.toString(),
                    "probe_detail" to (result.detail ?: "NO_DETAIL").take(160),
                    "latency_ms" to result.latencyMs.toString(),
                ),
            )
            if (attempt < maxAttempts) delay(650L * attempt)
        }
        return requireNotNull(lastResult) { "SERVICE_PROBE_NO_RESULT" }
    }

    data class EngineState(
        val service: ServiceId,
        val profileId: String,
        val port: Int,
        val running: Boolean,
        val resultCode: Int,
    )

    private data class Target(val component: Class<*>, val port: Int)

    private val targets = mapOf(
        ServiceId.YOUTUBE to Target(KSZYoutubeEngineService::class.java, 18101),
        ServiceId.DISCORD to Target(KSZDiscordEngineService::class.java, 18102),
        ServiceId.TELEGRAM to Target(KSZTelegramEngineService::class.java, 18103),
        ServiceId.INSTAGRAM to Target(KSZInstagramEngineService::class.java, 18104),
        ServiceId.TIKTOK to Target(KSZTiktokEngineService::class.java, 18105),
        ServiceId.X to Target(KSZXEngineService::class.java, 18106),
        ServiceId.FACEBOOK to Target(KSZFacebookEngineService::class.java, 18107),
        ServiceId.WHATSAPP to Target(KSZWhatsappEngineService::class.java, 18108),
        ServiceId.TWITCH to Target(KSZTwitchEngineService::class.java, 18109),
        ServiceId.SPOTIFY to Target(KSZSpotifyEngineService::class.java, 18110),
        ServiceId.ROBLOX to Target(KSZRobloxEngineService::class.java, 18111),
        ServiceId.OPENAI to Target(KSZOpenaiEngineService::class.java, 18112),
        ServiceId.GEMINI to Target(KSZGeminiEngineService::class.java, 18113),
        ServiceId.CLAUDE to Target(KSZClaudeEngineService::class.java, 18114),
        ServiceId.PERPLEXITY to Target(KSZPerplexityEngineService::class.java, 18115),
        ServiceId.GROK to Target(KSZGrokEngineService::class.java, 18116),
        ServiceId.DEEPSEEK to Target(KSZDeepseekEngineService::class.java, 18117),
        ServiceId.THREADS to Target(KSZThreadsEngineService::class.java, 18118),
        ServiceId.LINKEDIN to Target(KSZLinkedinEngineService::class.java, 18119),
        ServiceId.REDDIT to Target(KSZRedditEngineService::class.java, 18120),
        ServiceId.SNAPCHAT to Target(KSZSnapchatEngineService::class.java, 18121),
        ServiceId.PINTEREST to Target(KSZPinterestEngineService::class.java, 18122),
        ServiceId.SIGNAL to Target(KSZSignalEngineService::class.java, 18123),
        ServiceId.VIBER to Target(KSZViberEngineService::class.java, 18124),
        ServiceId.VIMEO to Target(KSZVimeoEngineService::class.java, 18125),
    )

    fun start(context: Context, profile: StrategyProfile): Boolean {
        val target = targets[profile.service] ?: return false
        if (profile.engineArgs.isEmpty()) return false
        val intent = engineIntent(context, profile, KSZServiceEngineHost.ACTION_START, target)
        val started = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
            true
        }.getOrDefault(false)
        KszEventLog.record(context, "engine_start_command", if (started) "INFO" else "ERROR", mapOf("service" to profile.service.name, "port" to target.port.toString()))
        return started
    }

    private fun engineIntent(
        context: Context,
        profile: StrategyProfile,
        action: String,
        target: Target,
    ): Intent = Intent(context, target.component).apply {
        this.action = action
        putExtra(KSZServiceEngineHost.EXTRA_PROFILE_ID, profile.id)
        putExtra(KSZServiceEngineHost.EXTRA_ARGS, profile.engineArgs.drop(1).toTypedArray())
        putExtra(KSZServiceEngineHost.EXTRA_PORT, target.port)
    }

    fun startAll(context: Context, profiles: Map<ServiceId, StrategyProfile>): Map<ServiceId, Boolean> =
        targets.keys.associateWith { service ->
            profiles[service]?.let { start(context, it) } ?: false
        }

    fun portFor(service: ServiceId): Int? = targets[service]?.port

    fun stop(context: Context, service: ServiceId): Boolean {
        val target = targets[service] ?: return false
        // Never start a worker just to deliver its STOP action. stopService()
        // is a no-op for a component that is not running and invokes onDestroy()
        // for an active worker, where the native engine is shut down.
        val stopped = runCatching {
            context.stopService(Intent(context, target.component))
        }.getOrDefault(false)
        if (stopped) {
            KszEventLog.record(context, "engine_stop_command", "INFO", mapOf("service" to service.name, "result" to "true"))
        }
        return stopped
    }

    fun stopAll(context: Context) {
        // This checks all declared components without creating 25 short-lived
        // Android services. Only already-running workers receive onDestroy().
        targets.keys.forEach { stop(context, it) }
    }

    fun registerStateReceiver(
        context: Context,
        onState: (EngineState) -> Unit,
    ): BroadcastReceiver {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action != KSZServiceEngineHost.ACTION_STATE) return
                val service = intent.getStringExtra(KSZServiceEngineHost.EXTRA_SERVICE)
                    ?.let { runCatching { ServiceId.valueOf(it) }.getOrNull() } ?: return
                val profileId = intent.getStringExtra(KSZServiceEngineHost.EXTRA_PROFILE_ID).orEmpty()
                val port = intent.getIntExtra(KSZServiceEngineHost.EXTRA_PORT, -1)
                val running = intent.getBooleanExtra(KSZServiceEngineHost.EXTRA_RUNNING, false)
                val code = intent.getIntExtra(KSZServiceEngineHost.EXTRA_RESULT_CODE, Int.MIN_VALUE)
                onState(EngineState(service, profileId, port, running, code))
            }
        }
        val filter = IntentFilter(KSZServiceEngineHost.ACTION_STATE)
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            context.registerReceiver(receiver, filter)
        }
        return receiver
    }

    fun unregisterStateReceiver(context: Context, receiver: BroadcastReceiver) {
        runCatching { context.unregisterReceiver(receiver) }
    }
}
