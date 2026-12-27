package com.kotestrategyz.android

import android.content.Context
import android.net.VpnService
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.SystemClock
import com.kotestrategyz.core.AwgHandshakePollPolicy
import com.kotestrategyz.core.VpnConfigParser
import io.github.dovecoteescapee.byedpi.services.ServiceManager
import io.github.dovecoteescapee.byedpi.services.appStatus
import io.github.dovecoteescapee.byedpi.data.AppStatus
import org.amnezia.awg.backend.GoBackend
import org.amnezia.awg.backend.Tunnel
import org.amnezia.awg.config.Config
import java.io.BufferedReader
import java.io.StringReader
import java.security.MessageDigest
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Adapter over the official AmneziaWG Android userspace backend.
 *
 * The AWG backend owns the single Android VpnService tunnel while connected.
 * The ByeDPI VpnService must therefore be stopped first; simultaneous TUN
 * instances are deliberately not attempted.
 */
object AmneziaWgController {
    private const val MAX_CONFIG_CHARS = 256 * 1024
    private const val BYEDPI_STOP_TIMEOUT_MS = 15_000L
    private const val STOP_POLL_INTERVAL_MS = 100L
    private val lock = Any()
    private val peerCheckExecutor = Executors.newSingleThreadScheduledExecutor()
    private val physicalNetworkLock = Any()
    private val physicalNetworks = LinkedHashMap<Int, Network>()
    // Keep the chosen physical underlay stable while it remains validated; a second
    // available transport must not tear down DIRECT/AWG socket binding.
    private var selectedPhysicalNetwork: Network? = null
    @Volatile private var physicalNetworkConnectivity: ConnectivityManager? = null
    @Volatile private var physicalNetworkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var physicalNetworkAppContext: Context? = null
    private val physicalNetworkGeneration = AtomicLong(0L)
    private val peerCheckGeneration = AtomicLong(0L)
    @Volatile private var peerCheckTask: ScheduledFuture<*>? = null
    @Volatile private var backend: GoBackend? = null
    @Volatile private var state: Tunnel.State = Tunnel.State.DOWN
    @Volatile private var configuredEndpoint: String? = null
    @Volatile private var activeConfigFingerprint: String? = null

    data class Diagnostics(
        val running: Boolean,
        val handshakeEpochSeconds: Long,
        val rxBytes: Long,
        val txBytes: Long,
        val endpoint: String?,
        val network: String,
        val validatedInternet: Boolean,
        val backendVersion: String
    )

    private val tunnel = object : Tunnel {
        override fun getName(): String = "kszawg"
        override fun onStateChange(newState: Tunnel.State) {
            state = newState
        }
    }

    fun authorizationIntent(context: Context) = VpnService.prepare(context)

    /** Lock-free callback-backed state snapshot; never waits for connect(). */
    fun isTunnelUp(): Boolean = state == Tunnel.State.UP

    /** True only when the live backend is running the exact encrypted last-known-good profile. */
    fun isActiveConfig(configText: String): Boolean = synchronized(lock) {
        val current = backend ?: return@synchronized false
        current.getState(tunnel) == Tunnel.State.UP &&
            activeConfigFingerprint == fingerprint(configText)
    }

    private fun fingerprint(configText: String): String = MessageDigest.getInstance("SHA-256")
        .digest(configText.toByteArray(Charsets.UTF_8))
        .joinToString("") { byte -> "%02x".format(byte) }

    /**
     * Match the portable importer grammar before handing the profile to the
     * pinned upstream parser: BOM is file metadata, and a leading semicolon is
     * a whole-line comment. Semicolons inside I1-I5 values must remain intact.
     */
    private fun nativeConfigText(configText: String): String =
        configText.removePrefix("\uFEFF")
            .lineSequence()
            .filterNot { it.trimStart().startsWith(';') }
            .joinToString("\n")

    private fun persistAwgReason(
        context: Context,
        event: String,
        reasonCode: String,
        userMessage: String,
        level: String = "INFO",
    ) {
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
            .edit()
            .putString("ksz_awg_last_transition_reason", userMessage.take(240))
            .apply()
        KszEventLog.record(context.applicationContext, event, level, mapOf("cause" to reasonCode))
    }

    /** Record observed lifecycle outcomes; never infer peer reachability from TUN state. */
    fun recordPeerHandshakeResult(context: Context, confirmed: Boolean) {
        if (confirmed) {
            // A confirmed peer response supersedes any pending post-underlay timeout.
            // Advance the generation as well as cancelling the Future so an already
            // dequeued callback cannot publish a stale timeout warning.
            peerCheckGeneration.incrementAndGet()
            peerCheckTask?.cancel(false)
            peerCheckTask = null
            persistAwgReason(context, "awg_peer_handshake_confirmed", "peer_handshake_confirmed",
                "Peer ответил: получен свежий handshake после запуска туннеля.")
            val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
            val routeMode = prefs.getString("ksz_mtproto_route_mode", com.kotestrategyz.core.MtProtoRouteMode.DEFAULT.name)
                ?: com.kotestrategyz.core.MtProtoRouteMode.DEFAULT.name
            val awgOwnsRoute = prefs.getBoolean("ksz_mtproto_awg_routes_all_ipv4", false)
            if (awgOwnsRoute && routeMode in setOf(
                    com.kotestrategyz.core.MtProtoRouteMode.AUTO.name,
                    com.kotestrategyz.core.MtProtoRouteMode.AWG_ONLY.name,
                )
            ) {
                KszEventLog.record(context.applicationContext, "mtproto_awg_handshake_route_refresh_requested",
                    details = mapOf("mode" to routeMode, "trigger" to "peer_handshake_confirmed"))
                // A fresh peer handshake changes AUTO/AWG_ONLY route readiness immediately.
                // Do not wait for the periodic route-mode polling interval.
                AmneziaMtProtoRelayService.reconfigure(context.applicationContext)
            }
        } else {
            val snapshot = diagnostics(context)
            val message = "Пир не отвечает (${snapshot.network}). Попробуйте Wi-Fi или другой профиль AmneziaWG."
            persistAwgReason(context, "awg_peer_handshake_not_confirmed", "peer_handshake_timeout", message, "WARN")
            KszEventLog.record(context.applicationContext, "awg_peer_handshake_not_confirmed", "WARN", mapOf(
                "attempt" to "2",
                "endpoint" to (snapshot.endpoint ?: "unknown"),
                "network" to snapshot.network,
            ))
        }
    }

    /**
     * Publish a stable validated physical underlay while AWG owns the VPN lifecycle.
     * Prefer the current binding while it remains valid, then Android's physical
     * default, then the active VPN's declared underlying network, and finally a
     * deterministic transport fallback. A second validated transport is not itself
     * a reason to clear a still-live binding.
     */
    private fun startPhysicalNetworkPublication(context: Context) {
        val connectivity = context.applicationContext
            .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        synchronized(physicalNetworkLock) {
            if (physicalNetworkCallback != null) return
            physicalNetworkAppContext = context.applicationContext
            physicalNetworkConnectivity = connectivity
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) =
                    safelyHandlePhysicalNetworkCallback("available", network) { refreshPhysicalNetwork(network) }

                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) =
                    safelyHandlePhysicalNetworkCallback("capabilities_changed", network) { refreshPhysicalNetwork(network) }

                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) =
                    safelyHandlePhysicalNetworkCallback("link_properties_changed", network) { refreshPhysicalNetwork(network) }

                override fun onLost(network: Network) =
                    safelyHandlePhysicalNetworkCallback("lost", network) {
                        synchronized(physicalNetworkLock) {
                            physicalNetworks.remove(network.hashCode())
                            publishPhysicalNetworkLocked()
                        }
                    }
            }
            physicalNetworkCallback = callback
            try {
                connectivity.registerNetworkCallback(
                    NetworkRequest.Builder()
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                        .build(),
                    callback,
                )
                @Suppress("DEPRECATION")
                connectivity.allNetworks.forEach(::refreshPhysicalNetwork)
            } catch (error: Throwable) {
                rethrowIfVmFatal(error)
                physicalNetworkCallback = null
                physicalNetworkConnectivity = null
                physicalNetworkAppContext = null
                physicalNetworks.clear()
                val failedGeneration = physicalNetworkGeneration.incrementAndGet()
                try {
                    KszPhysicalNetworkSocketBinder.clearSelectedNetwork(failedGeneration)
                } catch (clearFailure: Throwable) {
                    rethrowIfVmFatal(clearFailure)
                    error.addSuppressed(clearFailure)
                }
                tryPublishNativePhysicalNetworkSelection(-1, failedGeneration)?.let(error::addSuppressed)
                KszEventLog.record(context, "direct_underlay_publication_unavailable", "WARN",
                    mapOf("reason" to error.javaClass.simpleName))
            }
        }
    }

    /**
     * ConnectivityManager invokes these callbacks on a system-managed thread.
     * An exception escaping a callback can terminate the app process, so contain
     * failures at this boundary and leave physical DIRECT admission fail-closed.
     */
    private fun rethrowIfVmFatal(failure: Throwable) {
        if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
    }

    /** Native publication is best-effort; callers must revoke the Java binder on failure. */
    private fun tryPublishNativePhysicalNetworkSelection(networkId: Int, generation: Long): Throwable? =
        try {
            backend?.publishPhysicalNetworkSelection(networkId, generation)
            null
        } catch (failure: Throwable) {
            rethrowIfVmFatal(failure)
            failure
        }

    private inline fun safelyHandlePhysicalNetworkCallback(
        callback: String,
        network: Network,
        action: () -> Unit,
    ) {
        try {
            action()
        } catch (failure: Throwable) {
            rethrowIfVmFatal(failure)
            synchronized(physicalNetworkLock) {
                // Allocate the generation while holding the same lock as normal
                // publication. A racing callback cannot publish a newer selection
                // between this invalidation and the Java-side clear.
                val generation = physicalNetworkGeneration.incrementAndGet()
                physicalNetworks.remove(network.hashCode())
                try {
                    KszPhysicalNetworkSocketBinder.clearSelectedNetwork(generation)
                } catch (clearFailure: Throwable) {
                    rethrowIfVmFatal(clearFailure)
                    failure.addSuppressed(clearFailure)
                }
                tryPublishNativePhysicalNetworkSelection(-1, generation)?.let(failure::addSuppressed)
            }
            physicalNetworkAppContext?.let { context ->
                KszEventLog.record(context, "direct_underlay_callback_failed", "ERROR", mapOf(
                    "component" to callback,
                    "error_type" to failure.javaClass.simpleName,
                ))
            }
        }
    }

    private fun refreshPhysicalNetwork(network: Network) {
        val connectivity = physicalNetworkConnectivity ?: return
        // Let non-fatal platform errors reach the callback boundary for one
        // consistent fail-closed invalidation; never swallow VM-fatal failures.
        val capabilities = connectivity.getNetworkCapabilities(network)
        val links = connectivity.getLinkProperties(network)
        val eligible = capabilities != null && links != null &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
            !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
            (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) &&
            links.linkAddresses.isNotEmpty()
        synchronized(physicalNetworkLock) {
            if (eligible) physicalNetworks[network.hashCode()] = network
            else physicalNetworks.remove(network.hashCode())
            publishPhysicalNetworkLocked()
        }
    }

    /**
     * Resolve under the same lock as the candidate map. The previous Network is
     * sticky until its callback removes it; this prevents unrelated Wi-Fi/mobile
     * callbacks from repeatedly changing the socket-binding generation.
     */
    private fun resolvePhysicalNetworkLocked(connectivity: ConnectivityManager): Network? {
        selectedPhysicalNetwork?.let { bound ->
            if (physicalNetworks[bound.hashCode()] == bound) return bound
        }

        val active = connectivity.activeNetwork
        active?.let { network ->
            physicalNetworks[network.hashCode()]?.let { return it }
        }

        // Android's VPN-underlay accessor is hidden from the public SDK.
        // When activeNetwork is the VPN, choose deterministically from the
        // validated physical candidates collected by NetworkCallback.
        // Android does not expose an underlying Network on every vendor build.
        // Keep deterministic behavior rather than treating two valid transports
        // as an error; Wi-Fi is preferred, then cellular, then Ethernet.
        return physicalNetworks.values.minByOrNull { network ->
            val caps = connectivity.getNetworkCapabilities(network)
            when {
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> 0
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> 1
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> 2
                else -> 3
            }
        }
    }

    private fun publishPhysicalNetworkLocked() {
        val connectivity = physicalNetworkConnectivity ?: return
        val selected = resolvePhysicalNetworkLocked(connectivity)
        selectedPhysicalNetwork = selected
        val generation = physicalNetworkGeneration.incrementAndGet()
        val result = try {
            KszPhysicalNetworkSocketBinder.publishSelectedNetwork(connectivity, selected, generation)
        } catch (failure: Throwable) {
            rethrowIfVmFatal(failure)
            val failedGeneration = physicalNetworkGeneration.incrementAndGet()
            try {
                KszPhysicalNetworkSocketBinder.clearSelectedNetwork(failedGeneration)
            } catch (clearFailure: Throwable) {
                rethrowIfVmFatal(clearFailure)
                failure.addSuppressed(clearFailure)
            }
            tryPublishNativePhysicalNetworkSelection(-1, failedGeneration)?.let(failure::addSuppressed)
            physicalNetworkAppContext?.let { context ->
                KszEventLog.record(context, "direct_underlay_binder_publish_failed", "ERROR",
                    mapOf("error_type" to failure.javaClass.simpleName))
            }
            return
        }
        // Publish the exact same identity/generation to Go. A rejected or
        // ambiguous Android selection clears the native admission state.
        val nativeNetworkId =
            if (result == KszPhysicalNetworkSocketBinder.OK) selected?.hashCode()?.and(Int.MAX_VALUE) ?: -1 else -1
        val publishFailure = tryPublishNativePhysicalNetworkSelection(nativeNetworkId, generation)
        if (publishFailure != null) {
            // Revoke the Java binder first: even if Go/JNI cannot accept the clear,
            // bindSocketFd() will reject every stale native request as unavailable.
            val failedGeneration = physicalNetworkGeneration.incrementAndGet()
            try {
                KszPhysicalNetworkSocketBinder.clearSelectedNetwork(failedGeneration)
            } catch (clearFailure: Throwable) {
                rethrowIfVmFatal(clearFailure)
                publishFailure.addSuppressed(clearFailure)
            }
            tryPublishNativePhysicalNetworkSelection(-1, failedGeneration)?.let(publishFailure::addSuppressed)
            physicalNetworkAppContext?.let { context ->
                KszEventLog.record(context, "direct_underlay_native_publish_failed", "ERROR",
                    mapOf("error_type" to publishFailure.javaClass.simpleName))
            }
            return
        }
        if (result != KszPhysicalNetworkSocketBinder.OK) {
            physicalNetworkAppContext?.let { context ->
                KszEventLog.record(context, "direct_underlay_selection_not_ready", "WARN",
                    mapOf(
                        "reason" to physicalNetworkSelectionReason(result),
                        "result_code" to result.toString(),
                        "settings_count" to physicalNetworks.size.toString(),
                    ))
            }
        }
    }

    private fun physicalNetworkSelectionReason(result: Int): String = when (result) {
        KszPhysicalNetworkSocketBinder.NETWORK_UNAVAILABLE -> "network_unavailable"
        KszPhysicalNetworkSocketBinder.NETWORK_MISMATCH -> "network_mismatch"
        KszPhysicalNetworkSocketBinder.STALE_GENERATION -> "stale_generation"
        KszPhysicalNetworkSocketBinder.NETWORK_NOT_VALIDATED -> "network_not_validated"
        KszPhysicalNetworkSocketBinder.BIND_FAILED -> "socket_bind_failed"
        KszPhysicalNetworkSocketBinder.SOURCE_NOT_ON_NETWORK -> "source_not_on_network"
        KszPhysicalNetworkSocketBinder.FD_DUPLICATION_FAILED -> "fd_duplication_failed"
        KszPhysicalNetworkSocketBinder.OK -> "ready"
        else -> "unknown_result"
    }

    private fun stopPhysicalNetworkPublication() {
        var cleanupFailure: Throwable? = null
        var cleanupContext: Context? = null
        synchronized(physicalNetworkLock) {
            cleanupContext = physicalNetworkAppContext
            val connectivity = physicalNetworkConnectivity
            val callback = physicalNetworkCallback
            if (connectivity != null && callback != null) {
                try {
                    connectivity.unregisterNetworkCallback(callback)
                } catch (failure: Throwable) {
                    rethrowIfVmFatal(failure)
                    cleanupFailure = failure
                }
            }
            physicalNetworkCallback = null
            physicalNetworkConnectivity = null
            physicalNetworkAppContext = null
            physicalNetworks.clear()
            selectedPhysicalNetwork = null
            val generation = physicalNetworkGeneration.incrementAndGet()
            try {
                KszPhysicalNetworkSocketBinder.clearSelectedNetwork(generation)
            } catch (failure: Throwable) {
                rethrowIfVmFatal(failure)
                if (cleanupFailure == null) cleanupFailure = failure else cleanupFailure?.addSuppressed(failure)
            }
            tryPublishNativePhysicalNetworkSelection(-1, generation)?.let { failure ->
                if (cleanupFailure == null) cleanupFailure = failure else cleanupFailure?.addSuppressed(failure)
            }
        }
        cleanupFailure?.let { failure ->
            cleanupContext?.let {
                KszEventLog.record(it, "direct_underlay_stop_cleanup_failed", "ERROR",
                    mapOf("error_type" to failure.javaClass.simpleName))
            }
        }
    }

    private fun connectFailureMessage(error: Exception): Pair<String, String> {
        val code = error.message.orEmpty().substringBefore(':').trim()
        return when (code) {
            "VPN_PERMISSION_REQUIRED" ->
                "vpn_permission_required" to "Android не предоставил разрешение на VPN. Подтверди системный запрос и повтори запуск."
            "BYEDPI_STOP_TIMEOUT" ->
                "previous_vpn_stop_timeout" to "Предыдущая VPN-служба не подтвердила остановку за отведённое время; новый TUN не запускался."
            "AMNEZIAWG_ALREADY_RUNNING" ->
                "backend_already_running" to "Backend сообщил, что AmneziaWG уже запущен; повторный запуск не выполнялся."
            "AMNEZIAWG_DID_NOT_START" ->
                "backend_did_not_start" to "Backend не подтвердил запуск AmneziaWG. Проверь журнал диагностики."
            "AWG_CONFIG_SIZE_INVALID", "AMNEZIAWG_CONFIG_REQUIRED" ->
                "config_rejected" to "Конфигурация AmneziaWG не прошла проверку; туннель не запускался."
            else ->
                "startup_exception" to "Запуск AmneziaWG не завершён. Точная причина доступна в техническом журнале."
        }
    }

    /** Enforce Android per-app VPN inclusion for every path that installs an AWG profile. */
    private fun validateKszAppRouting(config: Config, appPackage: String) {
        val includedApps = config.getInterface().getIncludedApplications()
        val excludedApps = config.getInterface().getExcludedApplications()
        check(
            appPackage !in excludedApps &&
                (includedApps.isEmpty() || appPackage in includedApps)
        ) { "KSZ_DOH_REQUIRES_APP_INCLUDED_IN_AWG" }
    }

    // UI callers must never wait for the backend transaction lock: connect() holds
    // it across service handover and native TUN establishment (which can take seconds).
    // Tunnel.onStateChange publishes the authoritative state through this volatile field.
    fun isRunning(): Boolean = state == Tunnel.State.UP

    /** Snapshot of native peer counters plus the active Android network. Call off the main thread. */
    @Suppress("DEPRECATION")
    fun diagnostics(context: Context): Diagnostics = synchronized(lock) {
        val current = backend
        val running = current != null && runCatching { current.getState(tunnel) == Tunnel.State.UP }.getOrDefault(false)
        val handshake = if (running && current != null) runCatching { current.getLastHandshake(tunnel) }.getOrDefault(-2L) else -3L
        val stats = if (running && current != null) runCatching { current.getStatistics(tunnel) }.getOrNull() else null
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        // Inspect the physical underlay, not the VPN network created by this backend.
        val capabilities = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            connectivity?.allNetworks?.asSequence()
                ?.mapNotNull { connectivity.getNetworkCapabilities(it) }
                ?.filter { it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) }
                ?.sortedByDescending { it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) }
                ?.firstOrNull()
        } else null
        val transports = buildList {
            if (capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) add("Wi-Fi")
            if (capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true) add("мобильная сеть")
            if (capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true) add("Ethernet")
            if (capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) add("VPN")
        }.ifEmpty { listOf("не определена") }.joinToString(" + ")
        Diagnostics(
            running = running,
            handshakeEpochSeconds = handshake,
            rxBytes = stats?.totalRx() ?: 0L,
            txBytes = stats?.totalTx() ?: 0L,
            endpoint = configuredEndpoint,
            network = transports,
            validatedInternet = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true,
            backendVersion = if (running && current != null) runCatching { current.getVersion() }.getOrDefault("недоступна") else "—"
        )
    }

    /** Confirm that the peer completed a NEW handshake after the latest underlay bind refresh. */
    private fun scheduleUnderlayPeerHandshakeCheck(context: Context) {
        val baseline = lastHandshakeEpochSeconds()
        val generation = peerCheckGeneration.incrementAndGet()
        peerCheckTask?.cancel(false)
        val deadline = SystemClock.elapsedRealtime() + 30_000L
        scheduleUnderlayPeerHandshakeAttempt(
            context = context,
            generation = generation,
            baseline = baseline,
            deadlineElapsedRealtime = deadline,
            attempt = 0,
            delayMillis = 0L,
        )
    }

    /**
     * Observe immediately, then back off to 1s/2s/4s/8s while retaining the
     * original 30-second deadline and generation fence. Network callbacks
     * still trigger recovery immediately; this only reduces repeated polling.
     */
    private fun scheduleUnderlayPeerHandshakeAttempt(
        context: Context,
        generation: Long,
        baseline: Long,
        deadlineElapsedRealtime: Long,
        attempt: Int,
        delayMillis: Long,
    ) {
        peerCheckTask = peerCheckExecutor.schedule({
            if (peerCheckGeneration.get() != generation) return@schedule
            if (!isRunning()) {
                if (peerCheckGeneration.compareAndSet(generation, generation + 1)) {
                    peerCheckTask = null
                }
                return@schedule
            }

            val current = lastHandshakeEpochSeconds()
            if (baseline >= 0L && current > 0L && current > baseline) {
                if (peerCheckGeneration.compareAndSet(generation, generation + 1)) {
                    persistAwgReason(
                        context,
                        "awg_peer_handshake_confirmed_after_underlay",
                        "peer_handshake_recovered",
                        "После смены физической сети получен новый handshake от AWG peer.",
                    )
                    KszEventLog.record(context, "awg_peer_handshake_confirmed_after_underlay", details = mapOf(
                        "baseline_epoch_seconds" to baseline.toString(),
                        "handshake_epoch_seconds" to current.toString(),
                    ))
                    peerCheckTask = null
                }
                return@schedule
            }

            val remainingMillis = deadlineElapsedRealtime - SystemClock.elapsedRealtime()
            if (remainingMillis <= 0L) {
                if (peerCheckGeneration.compareAndSet(generation, generation + 1)) {
                    val snapshot = diagnostics(context)
                    persistAwgReason(
                        context,
                        "awg_peer_handshake_not_confirmed_after_underlay",
                        "peer_handshake_timeout",
                        "Пир не отвечает (" + snapshot.network + "). Попробуйте Wi-Fi или другой профиль AmneziaWG.",
                        "WARN",
                    )
                    KszEventLog.record(context, "awg_peer_handshake_not_confirmed_after_underlay", "WARN", mapOf(
                        "baseline_epoch_seconds" to baseline.toString(),
                        "last_handshake_epoch_seconds" to current.toString(),
                        "endpoint" to (snapshot.endpoint ?: "unknown"),
                        "network" to snapshot.network,
                    ))
                    peerCheckTask = null
                }
                return@schedule
            }

            val nextDelay = AwgHandshakePollPolicy.nextDelayMillis(
                attempt,
                remainingMillis,
            )
            scheduleUnderlayPeerHandshakeAttempt(
                context = context,
                generation = generation,
                baseline = baseline,
                deadlineElapsedRealtime = deadlineElapsedRealtime,
                attempt = attempt + 1,
                delayMillis = nextDelay,
            )
        }, delayMillis, TimeUnit.MILLISECONDS)
    }

    /**
     * Returns the backend's last-handshake Unix timestamp in seconds.
     * Values -1/-2/-3 retain the upstream backend's parse/error/inactive meanings;
     * zero means the peer has not completed a handshake yet.
     */
    fun lastHandshakeEpochSeconds(): Long = synchronized(lock) {
        val current = backend ?: return@synchronized -3L
        runCatching { current.getLastHandshake(tunnel) }.getOrDefault(-2L)
    }

    /**
     * Hand the last-known-good catalog to the classifier owned by the already-running
     * AWG TUN. Repository.currentVerified() rechecks the pinned publisher signature
     * and decodes the snapshot; native replacement validates a complete candidate
     * before atomically publishing it. Failure leaves traffic on the safe AWG path.
     */
    private fun applyVerifiedGeoCatalog(context: Context, activeBackend: GoBackend) {
        val catalog = GeoCatalogRuntime.repository(context.applicationContext).currentVerified()
        if (catalog == null) {
            KszEventLog.record(context, "geo_catalog_not_applied", "WARN",
                mapOf("reason" to "NO_VERIFIED_STORED_SNAPSHOT"))
            return
        }
        val envelope = catalog.nativeEnvelope
        if (envelope.isEmpty() || envelope.size > 16 * 1024 * 1024 ||
            envelope.any { (it.toInt() and 0xff) > 0x7f }) {
            KszEventLog.record(context, "geo_catalog_not_applied", "WARN",
                mapOf("reason" to "NATIVE_WIRE_SIZE_OR_ENCODING_INVALID", "revision" to catalog.revision.toString()))
            return
        }
        val result = runCatching {
            activeBackend.replaceLiveCatalogSnapshot(tunnel, String(envelope, Charsets.US_ASCII))
        }.getOrElse {
            KszEventLog.record(context, "geo_catalog_handoff_failed", "WARN",
                mapOf("reason" to it.javaClass.simpleName, "revision" to catalog.revision.toString()))
            return
        }
        if (result == 0) {
            KszEventLog.record(context, "geo_catalog_applied_to_tun",
                details = mapOf("revision" to catalog.revision.toString(),
                    "geo_ip_records" to catalog.geoIpRecords.size.toString(),
                    "geo_site_records" to catalog.geoSiteRecords.size.toString()))
        } else {
            KszEventLog.record(context, "geo_catalog_handoff_failed", "WARN",
                mapOf("reason" to "NATIVE_REJECTED_$result", "revision" to catalog.revision.toString()))
        }
    }

    /**
     * Install a publisher-signed catalog through the same repository used at startup.
     * The repository verifies the detached signature and full schema before atomically
     * persisting it. If the single AWG TUN is already up, refresh its live classifier;
     * otherwise the verified snapshot is applied on the next connect.
     *
     * Network retrieval is intentionally separate: callers must provide bounded,
     * already downloaded payload/signature bytes and must not run this on the UI thread.
     */
    fun installSignedGeoCatalog(
        context: Context,
        payloadBytes: ByteArray,
        detachedSignature: ByteArray,
    ): com.kotestrategyz.core.GeoCatalogInstallResult = synchronized(lock) {
        val appContext = context.applicationContext
        val repository = GeoCatalogRuntime.repository(appContext)
        val result = repository.install(payloadBytes, detachedSignature)
        when (result) {
            is com.kotestrategyz.core.GeoCatalogInstallResult.Installed -> {
                val activeBackend = backend
                if (activeBackend != null &&
                    runCatching { activeBackend.getState(tunnel) == Tunnel.State.UP }.getOrDefault(false)
                ) {
                    applyVerifiedGeoCatalog(appContext, activeBackend)
                }
                KszEventLog.record(appContext, "geo_catalog_verified_and_persisted",
                    details = mapOf("revision" to result.catalog.revision.toString()))
            }
            is com.kotestrategyz.core.GeoCatalogInstallResult.Rejected -> {
                KszEventLog.record(appContext, "geo_catalog_update_rejected", "WARN",
                    mapOf("reason" to result.reasonCode))
            }
        }
        result
    }

    /** Must be called off the main thread after VpnService authorization. */
    fun connect(context: Context, configText: String) = synchronized(lock) {
        require(configText.isNotBlank() && configText.length <= MAX_CONFIG_CHARS) {
            "AWG_CONFIG_SIZE_INVALID"
        }
        check(VpnService.prepare(context) == null) { "VPN_PERMISSION_REQUIRED" }

        // Validate the protocol and reject ordinary WireGuard profiles here.
        val portable = VpnConfigParser.parse(configText)
        check(portable.isValid) { portable.errors.joinToString("; ") }
        check(portable.summary?.protocol == com.kotestrategyz.core.VpnProtocol.AMNEZIA_WG) {
            "AMNEZIAWG_CONFIG_REQUIRED"
        }

        // The official parser understands the full AWG 3.1 configuration grammar.
        val config = Config.parse(BufferedReader(StringReader(nativeConfigText(configText))))
        // The native DoH bootstrap sockets are deliberately unprotected so Android
        // routes them through this VPN. Refuse profiles that exclude KSZ itself;
        // AllowedIPs alone cannot override Android's per-app VPN exclusion.
        val appPackage = context.applicationContext.packageName
        validateKszAppRouting(config, appPackage)
        KszEventLog.record(context, "awg_config_validated")
        // Keep only the public peer endpoint for diagnostics; never retain private keys.
        configuredEndpoint = Regex("(?im)^\\s*Endpoint\\s*=\\s*([^\\s#]+)").find(configText)?.groupValues?.get(1)

        // Android permits one active VpnService TUN per app/user. Stop either
        // KSZ mode and wait for its own service status to confirm teardown.
        persistAwgReason(context, "awg_start_requested", "start_requested",
            "Запуск запрошен; проверяются остановка предыдущей VPN-службы и создание туннеля.")
        KszEventLog.record(context, "awg_connect_requested")
        stopByeDpiAndAwait(context.applicationContext)

        val activeBackend = backend ?: GoBackend(context.applicationContext).also { backend = it }
        check(activeBackend.getState(tunnel) != Tunnel.State.UP) {
            "AMNEZIAWG_ALREADY_RUNNING"
        }
        activeBackend.setUnderlayChangeListener { event, tunnelUp, validatedCount, wifi, cellular, ipv4Count, ipv6Count ->
            val transports = buildList {
                if (wifi) add("wifi")
                if (cellular) add("cellular")
            }.ifEmpty { listOf("none") }.joinToString("+")
            val underlayLost = event == "LOST" || event.endsWith("_LOST")
            when (event) {
                "AWG_BIND_REFRESHED" -> {
                    persistAwgReason(
                        context.applicationContext, "awg_underlay_bind_refreshed", "udp_bind_refreshed",
                        "Новая физическая сеть подтверждена Android; UDP-сокеты AWG перепривязаны. Ответ peer ещё проверяется handshake.",
                    )
                    scheduleUnderlayPeerHandshakeCheck(context.applicationContext)
                }
                "AWG_BIND_REFRESH_FAILED" -> persistAwgReason(
                    context.applicationContext, "awg_underlay_bind_refresh_failed", "udp_bind_refresh_failed",
                    "Android обнаружил новую сеть, но перепривязать UDP-сокеты AWG не удалось. Связь с peer не подтверждена.",
                    "ERROR",
                )
                "AWG_BIND_REFRESH_DEFERRED" -> persistAwgReason(
                    context.applicationContext, "awg_underlay_bind_refresh_deferred", "no_validated_underlay",
                    "Физическая сеть временно не подтверждена Android; перепривязка UDP-сокетов отложена до появления доступной сети.",
                    "WARN",
                )
                else -> {
                    val underlayReason = when {
                        underlayLost -> "Физическая сеть потеряна; Android сообщил об изменении подложки. Перепривязка UDP-сокетов ожидает доступную сеть."
                        validatedCount == 0 -> "Физическая сеть обнаружена, но Android не подтвердил доступ в интернет."
                        else -> "Параметры физической сети изменились; доступность маршрута перепроверяется."
                    }
                    persistAwgReason(context.applicationContext, "awg_underlay_changed",
                        when {
                            underlayLost -> "underlay_lost"
                            validatedCount == 0 -> "underlay_not_validated"
                            else -> "underlay_changed"
                        }, underlayReason, if (underlayLost || validatedCount == 0) "WARN" else "INFO")
                }
            }
            KszEventLog.record(context.applicationContext, "awg_underlay_observed",
                if (event == "LOST" || validatedCount == 0) "WARN" else "INFO",
                mapOf(
                    "event" to event,
                    "tunnel_up" to tunnelUp.toString(),
                    "validated" to validatedCount.toString(),
                    "transport" to transports,
                    "ipv4_count" to ipv4Count.toString(),
                    "ipv6_count" to ipv6Count.toString(),
                ),
            )
        }
        startPhysicalNetworkPublication(context.applicationContext)
        try {
            activeBackend.setState(tunnel, Tunnel.State.UP, config)
            check(activeBackend.getState(tunnel) == Tunnel.State.UP && state == Tunnel.State.UP) {
                "AMNEZIAWG_DID_NOT_START"
            }
            // The initial Android callback may run before Go returns its tunnel
            // handle. Republish with a fresh generation now that the handle exists.
            synchronized(physicalNetworkLock) { publishPhysicalNetworkLocked() }
            applyVerifiedGeoCatalog(context.applicationContext, activeBackend)
            activeConfigFingerprint = fingerprint(configText)
            persistAwgReason(context, "awg_tunnel_started", "local_tunnel_up_waiting_peer",
                "Локальный TUN запущен; подтверждение связи с peer ожидается отдельно по handshake.")
            KszEventLog.record(context, "awg_connected")
            val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
            // AUTO may use the physical route when a split AWG profile does not cover
            // Telegram's IPv4 destinations. AWG_ONLY must fail closed in that case.
            val awgCoversTelegram = routesAllIpv4ThroughAwg(configText)
            prefs.edit().putBoolean("ksz_mtproto_awg_routes_all_ipv4", awgCoversTelegram).apply()
            val routeMode = prefs.getString("ksz_mtproto_route_mode", "AWG_ONLY") ?: "AWG_ONLY"
            if (awgCoversTelegram || routeMode == "AUTO" || routeMode == "DIRECT_ONLY" || routeMode == "DIRECT_WSS") {
                // The relay may already be alive on a previous route. Reconfigure
                // the existing listener so an AWG connect cannot be swallowed by
                // the duplicate-START guard while DIRECT_ONLY remains active.
                runCatching { AmneziaMtProtoRelayService.reconfigure(context.applicationContext) }
                    .onFailure { KszEventLog.record(context, "mtproto_relay_reconfigure_failed", "WARN", mapOf("reason" to it.javaClass.simpleName)) }
            } else {
                KszEventLog.record(context, "mtproto_relay_skipped", "WARN", mapOf(
                    "reason" to "AWG_PROFILE_DOES_NOT_ROUTE_ALL_IPV4", "mode" to routeMode,
                ))
            }
        } catch (error: Exception) {
            val (reasonCode, userMessage) = connectFailureMessage(error)
            persistAwgReason(context, "awg_connect_failed", reasonCode, userMessage, "ERROR")
            KszEventLog.record(context, "awg_connect_failed", "ERROR", mapOf("reason" to error.javaClass.simpleName))
            // A backend exception can occur after VPN establishment (for
            // example while protecting sockets). Never leave a half-started TUN.
            runCatching {
                if (activeBackend.getState(tunnel) == Tunnel.State.UP) {
                    activeBackend.setState(tunnel, Tunnel.State.DOWN, null)
                }
            }.onFailure { cleanupError ->
                error.addSuppressed(cleanupError)
            }
            activeBackend.setUnderlayChangeListener(null)
            stopPhysicalNetworkPublication()
            state = Tunnel.State.DOWN
            activeConfigFingerprint = null
            throw error
        }
    }

    /**
     * Replace the profile through the already-owned GoBackend instance. This is
     * intentionally separate from connect(): it never creates another backend,
     * never starts a second VpnService, and does not persist the candidate.
     * The caller owns handshake/probe verification and rollback.
     */
    fun replaceConfigForTransaction(context: Context, configText: String) = synchronized(lock) {
        require(configText.isNotBlank() && configText.length <= MAX_CONFIG_CHARS) {
            "AWG_CONFIG_SIZE_INVALID"
        }
        check(VpnService.prepare(context) == null) { "VPN_PERMISSION_REQUIRED" }
        val portable = VpnConfigParser.parse(configText)
        check(portable.isValid) { "AWG_CONFIG_INVALID" }
        check(portable.summary?.protocol == com.kotestrategyz.core.VpnProtocol.AMNEZIA_WG) {
            "AMNEZIAWG_CONFIG_REQUIRED"
        }
        val parsed = Config.parse(BufferedReader(StringReader(nativeConfigText(configText))))
        // Transactional profile replacement must preserve the same per-app VPN
        // guarantee as initial connect; otherwise unprotected DoH sockets can escape.
        validateKszAppRouting(parsed, context.applicationContext.packageName)
        val activeBackend = backend ?: error("AMNEZIAWG_BACKEND_UNAVAILABLE")
        val currentState = activeBackend.getState(tunnel)
        check(currentState == Tunnel.State.UP || currentState == Tunnel.State.DOWN) {
            "AMNEZIAWG_STATE_UNKNOWN"
        }
        if (currentState == Tunnel.State.UP) {
            activeBackend.setState(tunnel, Tunnel.State.DOWN, null)
            check(activeBackend.getState(tunnel) == Tunnel.State.DOWN) { "AMNEZIAWG_STOP_FAILED" }
        }
        state = Tunnel.State.DOWN
        activeConfigFingerprint = null
        try {
            activeBackend.setState(tunnel, Tunnel.State.UP, parsed)
            check(activeBackend.getState(tunnel) == Tunnel.State.UP && state == Tunnel.State.UP) {
                "AMNEZIAWG_RECONFIGURE_START_FAILED"
            }
            configuredEndpoint = Regex("(?im)^\\s*Endpoint\\s*=\\s*([^\\s#]+)")
                .find(configText)?.groupValues?.get(1)
            activeConfigFingerprint = fingerprint(configText)
            // A profile replacement creates a fresh native Device and classifier.
            // Reapply the last-known-good signed GeoIP/GeoSite snapshot before the
            // transaction coordinator begins handshake and route verification.
            applyVerifiedGeoCatalog(context.applicationContext, activeBackend)
            // Dependent MTProto routing is deliberately deferred until the coordinator
            // verifies handshake + a tunnel-bound probe and commits this profile.
            KszEventLog.record(context, "awg_config_replaced_transactionally")
        } catch (error: Exception) {
            runCatching {
                if (activeBackend.getState(tunnel) == Tunnel.State.UP) {
                    activeBackend.setState(tunnel, Tunnel.State.DOWN, null)
                }
            }.onFailure(error::addSuppressed)
            state = Tunnel.State.DOWN
            activeConfigFingerprint = null
            throw error
        }
    }

    /** Refresh MTProto routing only after a candidate or rollback profile is verified. */
    fun refreshDependentRoutesAfterVerifiedConfig(context: Context, configText: String) = synchronized(lock) {
        check(isRunning()) { "AWG_TUNNEL_NOT_UP_FOR_DEPENDENT_ROUTE_REFRESH" }
        refreshMtProtoRouteCapability(context.applicationContext, configText)
    }

    private fun refreshMtProtoRouteCapability(context: Context, configText: String) {
        val coversAllIpv4 = routesAllIpv4ThroughAwg(configText)
        val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit().putBoolean("ksz_mtproto_awg_routes_all_ipv4", coversAllIpv4).apply()
        val routeMode = prefs.getString("ksz_mtproto_route_mode", "AWG_ONLY") ?: "AWG_ONLY"
        if (coversAllIpv4 || routeMode == "AUTO" || routeMode == "DIRECT_ONLY" || routeMode == "DIRECT_WSS") {
            runCatching { AmneziaMtProtoRelayService.start(context) }
                .onFailure { KszEventLog.record(context, "mtproto_relay_start_failed", "WARN", mapOf("reason" to it.javaClass.simpleName)) }
        } else {
            AmneziaMtProtoRelayService.stop(context)
            KszEventLog.record(context, "mtproto_relay_skipped", "WARN", mapOf(
                "reason" to "AWG_PROFILE_DOES_NOT_ROUTE_ALL_IPV4", "mode" to routeMode,
            ))
        }
    }

    private fun routesAllIpv4ThroughAwg(configText: String): Boolean {
        val allowed = Regex("(?im)^\\s*AllowedIPs\\s*=\\s*([^\\r\\n#]+)")
            .findAll(configText)
            .flatMap { it.groupValues[1].split(',').asSequence() }
            .map { it.trim() }
            .toSet()
        return "0.0.0.0/0" in allowed ||
            ("0.0.0.0/1" in allowed && "128.0.0.0/1" in allowed)
    }

    /**
     * ServiceManager.stop() is asynchronous: it only dispatches STOP_ACTION.
     * Do not start a second VPN until ByeDPI has released its TUN descriptor.
     */
    private fun stopByeDpiAndAwait(context: Context) {
        if (appStatus.first != AppStatus.Running) return

        KszEventLog.record(context, "byedpi_stop_for_awg")
        ServiceManager.stop(context)
        val deadline = SystemClock.elapsedRealtime() + BYEDPI_STOP_TIMEOUT_MS
        while (appStatus.first == AppStatus.Running &&
            SystemClock.elapsedRealtime() < deadline
        ) {
            SystemClock.sleep(STOP_POLL_INTERVAL_MS)
        }
        check(appStatus.first != AppStatus.Running) {
            KszEventLog.record(context, "byedpi_stop_timeout", "ERROR")
            "BYEDPI_STOP_TIMEOUT"
        }
    }

    /** Must be called off the main thread. */
    fun disconnect(context: Context? = null) = synchronized(lock) {
        peerCheckGeneration.incrementAndGet()
        peerCheckTask?.cancel(false)
        peerCheckTask = null
        val activeBackend = backend ?: run {
            stopPhysicalNetworkPublication()
            activeConfigFingerprint = null
            context?.let { KszEventLog.record(it, "awg_disconnect_requested_but_inactive", "WARN") }
            return@synchronized
        }
        context?.let {
            persistAwgReason(it, "awg_disconnect_requested", "user_disconnect",
                "Отключение AmneziaWG запрошено пользователем.")
            KszEventLog.record(it, "awg_disconnect_requested")
            val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(it.applicationContext)
            prefs.edit().putBoolean("ksz_mtproto_awg_routes_all_ipv4", false).apply()
            val routeMode = prefs.getString("ksz_mtproto_route_mode", "AWG_ONLY") ?: "AWG_ONLY"
            if (routeMode == "AWG_ONLY") {
                AmneziaMtProtoRelayService.stop(it.applicationContext)
            } else {
                // AUTO keeps the relay alive and switches to a verified physical Network;
                // DIRECT_ONLY was never using the AWG tunnel for upstream sockets.
                KszEventLog.record(it, "mtproto_relay_kept_after_awg_disconnect", details = mapOf("mode" to routeMode))
            }
        }
        if (runCatching { activeBackend.getState(tunnel) == Tunnel.State.UP }.getOrDefault(false)) {
            activeBackend.setState(tunnel, Tunnel.State.DOWN, null)
        }
        activeBackend.setUnderlayChangeListener(null)
        stopPhysicalNetworkPublication()
        state = Tunnel.State.DOWN
        configuredEndpoint = null
        activeConfigFingerprint = null
        context?.let {
            KszEventLog.record(it, "awg_disconnected")
            val routeMode = androidx.preference.PreferenceManager.getDefaultSharedPreferences(it.applicationContext)
                .getString("ksz_mtproto_route_mode", "AWG_ONLY") ?: "AWG_ONLY"
            if (routeMode == "AUTO") {
                // Re-select immediately after the TUN is truly down; the service
                // will bind to a validated physical Network or fail closed.
                AmneziaMtProtoRelayService.reconfigure(it.applicationContext)
            }
        }
}
}
