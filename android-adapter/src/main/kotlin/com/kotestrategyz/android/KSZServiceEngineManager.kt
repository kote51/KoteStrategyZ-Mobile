package com.kotestrategyz.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import com.kotestrategyz.core.ServiceId
import com.kotestrategyz.core.StrategyProfile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Starts/stops the three native ByeDPI workers. Each component is declared
 * with a distinct android:process in the generated upstream manifest.
 *
 * This manager deliberately does not claim that traffic is routed through
 * them: the TUN->SOCKS dispatcher must consume their readiness broadcasts
 * and publish only verified loopback endpoints.
 */
object KSZServiceEngineManager {
    /** Starts all requested workers and returns only endpoints that pass a real service TLS/HTTP probe. */
    suspend fun startAndVerify(
        context: Context,
        profiles: Map<ServiceId, StrategyProfile>,
        timeoutMillis: Long = 15_000,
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
                !state.running && state.resultCode != KSZServiceEngineHost.ENGINE_STARTING ->
                    gate.completeExceptionally(IllegalStateException("ENGINE_START_FAILED:${state.service}:${state.resultCode}"))
            }
        }

        try {
            val launched = startAll(context, profiles)
            if (profiles.keys.any { launched[it] != true }) {
                throw IllegalStateException("NOT_ALL_SERVICE_ENGINES_STARTED")
            }

            val verified = LinkedHashMap<ServiceId, Int>()
            for ((service, profile) in profiles) {
                val state = runCatching {
                    withTimeoutOrNull(timeoutMillis) { pending.getValue(service).await() }
                }.getOrNull()
                if (state == null) {
                    stop(context, service)
                    continue
                }
                val probe = withContext(Dispatchers.IO) {
                    Socks5ServiceProbe.probe(
                        service = service,
                        profileId = profile.id,
                        proxyHost = "127.0.0.1",
                        proxyPort = state.port,
                        timeoutMillis = 4_000,
                    )
                }
                if (probe.passed) verified[service] = state.port else stop(context, service)
            }
            return verified
        } finally {
            unregisterStateReceiver(context, receiver)
        }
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
    )

    fun start(context: Context, profile: StrategyProfile): Boolean {
        val target = targets[profile.service] ?: return false
        if (profile.engineArgs.isEmpty()) return false
        val intent = Intent(context, target.component).apply {
            action = KSZServiceEngineHost.ACTION_START
            putExtra(KSZServiceEngineHost.EXTRA_PROFILE_ID, profile.id)
            putExtra(KSZServiceEngineHost.EXTRA_ARGS, profile.engineArgs.drop(1).toTypedArray())
            putExtra(KSZServiceEngineHost.EXTRA_PORT, target.port)
        }
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
            true
        }.getOrDefault(false)
    }

    fun startAll(context: Context, profiles: Map<ServiceId, StrategyProfile>): Map<ServiceId, Boolean> =
        targets.keys.associateWith { service ->
            profiles[service]?.let { start(context, it) } ?: false
        }

    fun stop(context: Context, service: ServiceId): Boolean {
        val target = targets[service] ?: return false
        val intent = Intent(context, target.component).apply {
            action = KSZServiceEngineHost.ACTION_STOP
        }
        return runCatching { context.startService(intent) != null }.getOrDefault(false)
    }

    fun stopAll(context: Context) {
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
