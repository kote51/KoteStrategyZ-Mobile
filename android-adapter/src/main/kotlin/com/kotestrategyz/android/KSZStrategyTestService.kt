package com.kotestrategyz.android

import android.app.Activity
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.ResultReceiver
import android.util.Log
import com.kotestrategyz.core.ServiceId
import io.github.dovecoteescapee.byedpi.core.ByeDpiProxy
import io.github.dovecoteescapee.byedpi.core.ByeDpiProxyCmdPreferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Runs candidate profiles in a separate Android process. Native ByeDPI globals
 * are therefore isolated from the live VPN process while candidate tests run.
 */
class KSZStrategyTestService : Service() {
    companion object {
        const val ACTION_TEST = "com.kotestrategyz.mobile.action.TEST_STRATEGY"
        const val EXTRA_PROFILE_ID = "profile_id"
        const val EXTRA_TARGET_SERVICE = "target_service"
        const val EXTRA_ARGS = "strategy_args"
        const val EXTRA_RECEIVER = "result_receiver"
        const val EXTRA_SERVICE_NAMES = "service_names"
        const val EXTRA_SERVICE_RESULTS = "service_results"
        const val EXTRA_SERVICE_DETAILS = "service_details"
        private const val TAG = "KSZStrategyTest"
        private const val TEST_PORT = 18080
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var testJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != ACTION_TEST) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        val profileId = intent.getStringExtra(EXTRA_PROFILE_ID).orEmpty()
        val args = intent.getStringArrayExtra(EXTRA_ARGS)?.toList().orEmpty()
        val receiver = intent.resultReceiverExtra()
        val targetService = intent.getStringExtra(EXTRA_TARGET_SERVICE)
            ?.let { runCatching { ServiceId.valueOf(it) }.getOrNull() }
        if (targetService == null || !Socks5ServiceProbe.supports(targetService)) {
            sendResult(receiver, emptyMap(), "INVALID_TARGET_SERVICE", ServiceId.YOUTUBE)
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        if (testJob?.isActive == true) {
            sendResult(receiver, emptyMap(), "TEST_ALREADY_RUNNING", targetService)
            return START_NOT_STICKY
        }
        testJob = scope.launch {
            try {
                val results = runCandidate(profileId, args, targetService)
                sendResult(receiver, results, null, targetService)
            } catch (error: Exception) {
                val candidateReason = error.message?.removePrefix("TEST_PROXY_")
                val reason = candidateReason?.takeIf {
                    it in setOf("NATIVE_ARGS_REJECTED", "NATIVE_LISTENER_FAILED", "NATIVE_EXCEPTION", "START_TIMEOUT") ||
                        Regex("NATIVE_EXIT_-?[0-9]+").matches(it)
                } ?: error.javaClass.simpleName
                // Do not log arbitrary exception messages: they may contain host, URL, or native argv data.
                Log.w(TAG, "Candidate test failed: $profileId ($reason)")
                KszEventLog.record(this@KSZStrategyTestService, "strategy_candidate_failed", "WARN", mapOf(
                    "service" to targetService.name,
                    "profile" to profileId,
                    "reason" to reason,
                ))
                sendResult(receiver, mapOf(targetService to (false to reason)), reason, targetService)
            } finally {
                stopSelfResult(startId)
            }
        }
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun Intent.resultReceiverExtra(): ResultReceiver? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(EXTRA_RECEIVER, ResultReceiver::class.java)
        } else {
            getParcelableExtra(EXTRA_RECEIVER)
        }

    private suspend fun runCandidate(
        profileId: String,
        strategyArgs: List<String>,
        targetService: ServiceId,
    ): Map<ServiceId, Pair<Boolean, String>> {
        require(profileId.isNotBlank())
        require(strategyArgs.isNotEmpty())
        val proxy = ByeDpiProxy()
        // Keep argv boundaries identical to the live engine host. Rebuilding a
        // shell-style command string can merge/split strategy tokens and make
        // valid native arguments fail before the candidate is actually tested.
        val commandArgs = (listOf("ciadpi", "-i", "127.0.0.1", "-p", TEST_PORT.toString()) + strategyArgs)
            .map { token -> token.replace("{sni}", serviceSni(targetService)) }
            .toTypedArray()
        KszEventLog.record(this, "strategy_candidate_arguments_prepared", details = mapOf(
            "service" to targetService.name,
            "profile" to profileId,
            "argument_count" to commandArgs.size.toString(),
        ))
        val proxyPreferences = ByeDpiProxyCmdPreferences(commandArgs)
        val nativeExit = CompletableDeferred<Int>()
        val proxyJob = scope.launch {
            try {
                nativeExit.complete(proxy.startProxy(proxyPreferences))
            } catch (error: Exception) {
                nativeExit.completeExceptionally(error)
                throw error
            }
        }

        try {
            waitForSocksProxy(proxyJob, nativeExit)
            val results = LinkedHashMap<ServiceId, Pair<Boolean, String>>()
            for (service in listOf(targetService)) {
                val result = Socks5ServiceProbe.probe(
                    service = service,
                    profileId = profileId,
                    proxyHost = "127.0.0.1",
                    proxyPort = TEST_PORT,
                    timeoutMillis = 3000,
                )
                results[service] = result.passed to (result.detail ?: "NO_DETAIL")
            }
            return results
        } finally {
            runCatching { proxy.stopProxy() }
            runCatching { proxyJob.cancelAndJoin() }
        }
    }

    private fun serviceSni(service: ServiceId): String = when (service) {
        ServiceId.YOUTUBE -> "www.youtube.com"
        ServiceId.DISCORD -> "discord.com"
        ServiceId.TELEGRAM -> "telegram.org"
        else -> "www.google.com"
    }

    private suspend fun waitForSocksProxy(proxyJob: Job, nativeExit: CompletableDeferred<Int>) {
        repeat(80) {
            if (proxyJob.isCompleted) {
                val result = runCatching { nativeExit.await() }.getOrNull()
                val reason = when (result) {
                    -1001 -> "NATIVE_ARGS_REJECTED"
                    -1002 -> "NATIVE_LISTENER_FAILED"
                    null -> "NATIVE_EXCEPTION"
                    else -> "NATIVE_EXIT_$result"
                }
                KszEventLog.record(this, "strategy_candidate_native_exit", "WARN", mapOf(
                    "result" to (result?.toString() ?: "exception"),
                    "reason" to reason,
                ))
                throw IllegalStateException("TEST_PROXY_$reason")
            }
            val ready = withContext(Dispatchers.IO) {
                try {
                    Socket().use { socket ->
                        socket.connect(InetSocketAddress("127.0.0.1", TEST_PORT), 250)
                        socket.soTimeout = 250
                        socket.getOutputStream().write(byteArrayOf(0x05, 0x01, 0x00))
                        val input = socket.getInputStream()
                        input.read() == 0x05 && input.read() == 0x00
                    }
                } catch (_: Exception) {
                    false
                }
            }
            if (ready) return
            delay(100)
        }
        throw IllegalStateException("TEST_PROXY_START_TIMEOUT")
    }

    private fun sendResult(
        receiver: ResultReceiver?,
        results: Map<ServiceId, Pair<Boolean, String>>,
        error: String?,
        targetService: ServiceId,
    ) {
        val names = arrayOf(targetService.name)
        val passed = booleanArrayOf(results[targetService]?.first == true)
        val details = arrayOf(results[targetService]?.second ?: error ?: "NO_RESULT")
        val bundle = android.os.Bundle().apply {
            putStringArray(EXTRA_SERVICE_NAMES, names)
            putBooleanArray(EXTRA_SERVICE_RESULTS, passed)
            putStringArray(EXTRA_SERVICE_DETAILS, details)
            putString("error", error)
        }
        receiver?.send(Activity.RESULT_OK, bundle)
    }

    override fun onDestroy() {
        testJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }
}
