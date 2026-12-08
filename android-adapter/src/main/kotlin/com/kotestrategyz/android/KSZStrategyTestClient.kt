package com.kotestrategyz.android

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import com.kotestrategyz.core.ServiceId
import com.kotestrategyz.core.StrategyProfile
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume

object KSZStrategyTestClient {
    suspend fun testCandidate(
        context: Context,
        profile: StrategyProfile,
        targetService: ServiceId,
    ): Map<ServiceId, Boolean> = withTimeout(30_000) {
        suspendCancellableCoroutine { continuation ->
            val receiver = object : ResultReceiver(Handler(Looper.getMainLooper())) {
                override fun onReceiveResult(resultCode: Int, resultData: android.os.Bundle?) {
                    if (!continuation.isActive) return
                    val names = resultData?.getStringArray(KSZStrategyTestService.EXTRA_SERVICE_NAMES) ?: emptyArray()
                    val passed = resultData?.getBooleanArray(KSZStrategyTestService.EXTRA_SERVICE_RESULTS) ?: booleanArrayOf()
                    val values = mutableMapOf<ServiceId, Boolean>()
                    for (index in names.indices) {
                        val service = runCatching { ServiceId.valueOf(names[index]) }.getOrNull()
                        if (service != null && index < passed.size) values[service] = passed[index]
                    }
                    if (targetService !in values) values[targetService] = false
                    continuation.resume(values)
                }
            }

            val args = profile.engineArgs.drop(1).toTypedArray()
            val intent = Intent(context, KSZStrategyTestService::class.java).apply {
                action = KSZStrategyTestService.ACTION_TEST
                putExtra(KSZStrategyTestService.EXTRA_PROFILE_ID, profile.id)
                putExtra(KSZStrategyTestService.EXTRA_TARGET_SERVICE, targetService.name)
                putExtra(KSZStrategyTestService.EXTRA_ARGS, args)
                putExtra(KSZStrategyTestService.EXTRA_RECEIVER, receiver)
            }
            try {
                context.startService(intent)
            } catch (_: Exception) {
                if (continuation.isActive) continuation.resume(mapOf(targetService to false))
            }
            continuation.invokeOnCancellation {
                runCatching { context.stopService(intent) }
            }
        }
    }

    private inline fun <K, V, R : Any> Iterable<K>.associateNotNull(
        transform: (K) -> Pair<R, V>?,
    ): Map<R, V> = mapNotNull(transform).toMap()
}
