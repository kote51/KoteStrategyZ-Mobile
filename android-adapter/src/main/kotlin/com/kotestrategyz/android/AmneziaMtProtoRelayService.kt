package com.kotestrategyz.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import io.github.dovecoteescapee.byedpi.data.AppStatus
import io.github.dovecoteescapee.byedpi.data.Mode
import io.github.dovecoteescapee.byedpi.services.ByeDpiVpnService
import io.github.dovecoteescapee.byedpi.services.appStatus
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.preference.PreferenceManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Keeps the local MTProto relay alive while AmneziaWG owns Android's VPN slot.
 * Upstream sockets are deliberately NOT protected: Android routes them through
 * the active AWG TUN according to that profile's AllowedIPs.
 */
class AmneziaMtProtoRelayService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var startJob: kotlinx.coroutines.Job? = null
    @Volatile private var selfRepairJob: kotlinx.coroutines.Job? = null
    @Volatile private var startupComplete = false
    @Volatile private var pendingSelfRepair = false
    @Volatile private var relay: MtProtoProxyServer? = null
    @Volatile private var activeSettings: MtProtoProxySettings? = null
    private val physicalNetworkIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val physicalNetworkDetails = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Boolean>>()
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val relayRestartMutex = Mutex()
    private val underlayEventMutex = Mutex()
    private val pendingUnderlayInvalidationHandles =
        java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
    // Android Network DNS may ignore Future.cancel(true). Isolate AWG and
    // physical probes so one stuck resolver cannot starve the other route.
    // Each queue is bounded to one waiting task and cancelled tasks are purged.
    private val awgAutoRouteProbeExecutor = createAutoRouteProbeExecutor("KSZ-MTProto-AWGProbe")
    private val physicalAutoRouteProbeExecutor = createAutoRouteProbeExecutor("KSZ-MTProto-PhysicalProbe")
    private val autoRouteProbeInFlight = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun createAutoRouteProbeExecutor(name: String) =
        java.util.concurrent.ThreadPoolExecutor(
            1,
            1,
            0L,
            java.util.concurrent.TimeUnit.MILLISECONDS,
            java.util.concurrent.ArrayBlockingQueue<Runnable>(1),
            { task -> Thread(task, name).apply { isDaemon = true } },
            java.util.concurrent.ThreadPoolExecutor.AbortPolicy(),
        )

    private fun autoRouteProbeExecutor(route: com.kotestrategyz.core.MtProtoUpstreamRoute) =
        if (route == com.kotestrategyz.core.MtProtoUpstreamRoute.AMNEZIAWG) {
            awgAutoRouteProbeExecutor
        } else {
            physicalAutoRouteProbeExecutor
        }

    private fun purgeAutoRouteProbeExecutors() {
        awgAutoRouteProbeExecutor.purge()
        physicalAutoRouteProbeExecutor.purge()
    }
    // Every underlay event supersedes pending recovery work. Only the newest
    // generation may rebind the listener or publish a health result.
    private val underlayChangeGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    private val underlayRecoveryStateLock = Any()
    @Volatile private var lastAutoRouteEvaluationAtMs = 0L
    @Volatile private var lastModeEvaluationAtMs = 0L
    @Volatile private var lastModeRestartAtMs = -30_000L
    @Volatile private var awgRouteReadyAtMs = 0L
    // Route binding may be rebuilt by periodic health checks. Emit selection
    // diagnostics only when the effective physical underlay actually changes.
    private val lastDirectNetworkSelectionSignature = java.util.concurrent.atomic.AtomicReference<String?>(null)
    @Volatile private var selectedRoute: SelectedRouteBinding? = null

    private data class SelectedRouteBinding(
        val mode: com.kotestrategyz.core.MtProtoRouteMode,
        val route: com.kotestrategyz.core.MtProtoUpstreamRoute,
        val routeName: String,
        val routeIdentity: String,
        val prepareSocket: (java.net.Socket) -> Boolean,
        val verifyConnected: (java.net.Socket) -> Boolean,
        val resolveHost: (String) -> Array<java.net.InetAddress>,
        val awaitUpstreamReady: () -> Boolean,
        val allowDirectTcpFallback: Boolean,
        val allowIpv6DirectRoute: Boolean,
    ) {
        // routeIdentity is the exact Android Network selected for this binding:
        // physical:<handle> for DIRECT or awg:<handle> for AmneziaWG.
        val networkHandle: Long? get() = routeIdentity.substringAfter(':').toLongOrNull()
    }

    private fun isPhysicalUnderlayInvalidationPending(binding: SelectedRouteBinding?): Boolean {
        if (binding?.route != com.kotestrategyz.core.MtProtoUpstreamRoute.PHYSICAL_NETWORK) return false
        val handle = binding.networkHandle ?: return false
        return pendingUnderlayInvalidationHandles.contains(handle)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startupComplete = false
        pendingSelfRepair = false
        PreferenceManager.getDefaultSharedPreferences(applicationContext).edit()
            .putString("ksz_mtproto_proxy_state", "STARTING")
            .putBoolean("ksz_mtproto_proxy_running", false)
            .apply()
        createChannel()
        startForeground(NOTIFICATION_ID, notification())
        val connectivity = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (connectivity != null) {
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) =
                    safelyHandleUnderlayNetworkCallback("available", network) {
                        val caps = connectivity.getNetworkCapabilities(network)
                            ?: return@safelyHandleUnderlayNetworkCallback
                        if (isPhysicalUnderlay(caps)) {
                            val details = underlayDetails(caps)
                            physicalNetworkDetails[network.toString()] = details
                            if (physicalNetworkIds.add(network.toString()) && details.second) {
                                // Recovery is queued off the system callback thread.
                                onUnderlayNetworkChanged("available", network, details)
                            }
                        }
                    }

                override fun onLost(network: Network) =
                    safelyHandleUnderlayNetworkCallback("lost", network) {
                        val details = physicalNetworkDetails.remove(network.toString())
                        if (physicalNetworkIds.remove(network.toString())) {
                            onUnderlayNetworkChanged("lost", network, details)
                        }
                    }

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) =
                    safelyHandleUnderlayNetworkCallback("capabilities_changed", network) {
                        val networkId = network.toString()
                        if (isPhysicalUnderlay(caps)) {
                            val details = underlayDetails(caps)
                            val previousDetails = physicalNetworkDetails.put(networkId, details)
                            val newlyTracked = physicalNetworkIds.add(networkId)
                            // A tracked network can become VALIDATED (or lose validation)
                            // without receiving a second onAvailable callback.
                            if (newlyTracked || previousDetails != details) {
                                onUnderlayNetworkChanged(
                                    if (newlyTracked) "capabilities" else "capabilities_changed",
                                    network,
                                    details,
                                )
                            }
                        } else if (physicalNetworkIds.remove(networkId)) {
                            val previousDetails = physicalNetworkDetails.remove(networkId)
                            onUnderlayNetworkChanged("capabilities_lost", network, previousDetails)
                        }
                    }
            }
            // Seed existing physical networks before callback registration.
            // Android may replay onAvailable for networks that are already present.
            @Suppress("DEPRECATION")
            connectivity.allNetworks.forEach { network ->
                val caps = connectivity.getNetworkCapabilities(network)
                if (caps != null && isPhysicalUnderlay(caps)) {
                    physicalNetworkIds.add(network.toString())
                    physicalNetworkDetails[network.toString()] = underlayDetails(caps)
                }
            }
            networkCallback = callback
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            runCatching { connectivity.registerNetworkCallback(request, callback) }
                .onFailure { KszEventLog.record(this, "mtproto_network_callback_failed", "WARN", mapOf("reason" to it.javaClass.simpleName)) }
        }
    }

    private inline fun safelyHandleUnderlayNetworkCallback(
        callback: String,
        network: Network,
        action: () -> Unit,
    ) {
        try {
            action()
        } catch (failure: Throwable) {
            if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
            val id = network.toString()
            physicalNetworkIds.remove(id)
            physicalNetworkDetails.remove(id)
            underlayChangeGeneration.incrementAndGet()
            KszEventLog.record(applicationContext, "mtproto_network_callback_failed", "ERROR", mapOf(
                "component" to callback,
                "error_type" to failure.javaClass.simpleName,
            ))
        }
    }

    private fun loadRelaySecret(prefs: android.content.SharedPreferences): String {
        return try {
            val result = MtProtoSecretStore(prefs).loadOrCreateResult()
            if (result.regenerated) {
                prefs.edit().putString(
                    "ksz_mtproto_secret_notice",
                    "Секрет Telegram-прокси пересоздан, обновите прокси в Telegram по ссылке"
                ).apply()
                KszEventLog.record(applicationContext, "mtproto_secret_store_recovered", details = mapOf(
                    "store_error_class" to (result.storeErrorClass ?: "unknown"),
                    "stage" to (result.stage ?: "decrypt"),
                ))
                KszEventLog.record(applicationContext, "mtproto_secret_regenerated")
            }
            result.secret
        } catch (error: MtProtoSecretStore.StoreFailure) {
            KszEventLog.record(applicationContext, "mtproto_secret_store_unavailable", "ERROR", mapOf(
                "store_error_class" to (error.cause?.javaClass?.simpleName ?: error.javaClass.simpleName),
                "stage" to error.stage,
            ))
            throw error
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_RECONFIGURE_MTPROTO && startJob?.isActive == true) {
            scope.launch {
                runCatching {
                    while (!startupComplete && isActive) delay(50L)
                    relayRestartMutex.withLock {
                        val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
                        val secret = loadRelaySecret(prefs)
                        val settings = MtProtoProxySettings(secretHex = secret)
                        val binding = buildSelectedRouteBinding(prefs)
                        val currentBinding = selectedRoute
                        val unchanged = relay?.isRunning() == true &&
                            activeSettings?.secretHex == secret &&
                            isSameRouteBinding(currentBinding, binding)
                        if (unchanged) {
                            KszEventLog.record(applicationContext, "mtproto_reconfigure_skipped", details = mapOf(
                                "reason" to "same_route_and_secret",
                                "mode" to binding.mode.name,
                                "route" to binding.routeName,
                            ))
                            return@withLock
                        }
                        restartListener(settings, "EXPLICIT_RECONFIGURE", binding)
                        activeSettings = settings
                        selectedRoute = binding
                        prefs.edit()
                            .putBoolean("ksz_mtproto_proxy_running", relay?.isRunning() == true)
                            .putBoolean("ksz_mtproto_proxy_healthy", false)
                            .putString(
                                "ksz_mtproto_proxy_state",
                                if (binding.route == com.kotestrategyz.core.MtProtoUpstreamRoute.UNAVAILABLE) "WAITING_FOR_NETWORK" else "STARTING",
                            )
                            .putString(
                                "ksz_mtproto_proxy_error",
                                if (binding.route == com.kotestrategyz.core.MtProtoUpstreamRoute.UNAVAILABLE) "Ожидаем проверенный маршрут до Telegram" else "",
                            )
                            .apply()
                        KszEventLog.record(applicationContext, "mtproto_relay_reconfigured", details = mapOf(
                            "route" to binding.routeName,
                            "mode" to binding.mode.name,
                        ))
                    }
                }.onFailure { error ->
                    if (error is CancellationException) throw error
                    // A failed rebind must never leave the old listener accepting
                    // clients on a route/secret that is no longer current.
                    runCatching { relay?.close() }
                    relay = null
                    selectedRoute = null
                    PreferenceManager.getDefaultSharedPreferences(applicationContext).edit()
                        .putBoolean("ksz_mtproto_proxy_running", false)
                        .putBoolean("ksz_mtproto_proxy_healthy", false)
                        .putString("ksz_mtproto_proxy_state", "ROUTE_ERROR")
                        .putString("ksz_mtproto_proxy_error", "SECRET_ROTATION_RECONFIGURE_FAILED")
                        .apply()
                    KszEventLog.record(applicationContext, "mtproto_reconfigure_failed", "ERROR",
                        mapOf("reason" to error.javaClass.simpleName))
                }
            }
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_RECOVER && startJob?.isActive == true) {
            if (!startupComplete) {
                pendingSelfRepair = true
            } else if (selfRepairJob?.isActive != true) {
                selfRepairJob = scope.launch { selfCheckAndRepair() }
            }
            return START_NOT_STICKY
        }
        // A duplicate START is a no-op only when it requests the active mode.
        // If the caller changed route policy, delegate to the same serialized
        // reconfiguration path used by the route selector and never retain a stale mode.
        if (startJob?.isActive == true) {
            val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
            val requestedMode = readRouteMode(prefs)
            val activeMode = selectedRoute?.mode
            if (intent?.action == ACTION_START && startupComplete &&
                (activeMode == null || activeMode != requestedMode)
            ) {
                KszEventLog.record(applicationContext, "mtproto_relay_start_mode_mismatch", "INFO", mapOf(
                    "active_route_mode" to (activeMode?.name ?: "unknown"),
                    "requested_route_mode" to requestedMode.name,
                    "action" to ACTION_START,
                    "start_id" to startId.toString(),
                ))
                return onStartCommand(
                    Intent(this, AmneziaMtProtoRelayService::class.java).setAction(ACTION_RECONFIGURE_MTPROTO),
                    flags,
                    startId,
                )
            }
            KszEventLog.record(applicationContext, "mtproto_relay_start_ignored", "INFO", mapOf(
                "reason" to if (activeMode == requestedMode) "duplicate_same_route_mode" else "startup_in_progress",
                "action" to (intent?.action ?: "null"),
                "active_route_mode" to (activeMode?.name ?: "unknown"),
                "requested_route_mode" to requestedMode.name,
                "service_owner" to "AmneziaMtProtoRelayService",
                "startup_complete" to startupComplete.toString(),
                "start_id" to startId.toString(),
            ))
            return START_NOT_STICKY
        }
        startJob = scope.launch {
            runCatching {
                val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
                val secret = loadRelaySecret(prefs)
                val settings = MtProtoProxySettings(secretHex = secret)
                activeSettings = settings
                val mtProxyEndpoint = MtProxyEndpointStore(prefs).load()
                var selectedBinding: SelectedRouteBinding? = null
                var selectedServer: MtProtoProxyServer? = null
                var startupGeneration = 0L
                // A network callback can arrive while the listener is being opened.
                // Publish the binding and relay atomically with the generation check;
                // otherwise close the stale candidate and select again.
                while (true) {
                    startupGeneration = underlayChangeGeneration.get()
                    // During AUTO startup, do not race the relay against a
                    // freshly-created TUN. Give the peer a bounded readiness window;
                    // only fall back to a validated physical Network after that gate.
                    if (readRouteMode(prefs) == com.kotestrategyz.core.MtProtoRouteMode.AUTO &&
                        prefs.getBoolean("ksz_mtproto_awg_routes_all_ipv4", false) &&
                        AmneziaWgController.isRunning() && hasUsableAwgNetwork()
                    ) {
                        val awgReady = awaitAwgReadyForCandidateProbe()
                        if (!awgReady) {
                            KszEventLog.record(applicationContext, "mtproto_auto_awg_startup_not_ready", "WARN", mapOf(
                                "reason" to "peer_handshake_or_awg_dns_not_ready",
                                "fallback" to "validated_physical_network_only",
                                "handshake_age_s" to handshakeAge(),
                            ))
                        }
                    }
                    val binding = buildSelectedRouteBinding(prefs)
                    val server = MtProtoProxyServer(
                        settings = settings,
                        // DNS and every upstream socket share this immutable Network binding.
                        prepareSocket = binding.prepareSocket,
                        verifyConnected = binding.verifyConnected,
                        resolveHost = binding.resolveHost,
                        connectTimeoutMillis = 6_000,
                        eventContext = applicationContext,
                        mtProxyEndpoint = mtProxyEndpoint,
                        awaitUpstreamReady = binding.awaitUpstreamReady,
                        allowDirectTcpFallback = binding.allowDirectTcpFallback,
                        routeLabel = binding.routeName,
                        allowIpv6DirectRoute = binding.allowIpv6DirectRoute,
                        cacheNetworkHandle = binding.networkHandle,
                    )
                    server.start()
                    server.setWaitingForNetwork(
                        binding.route == com.kotestrategyz.core.MtProtoUpstreamRoute.UNAVAILABLE
                    )
                    val published = synchronized(underlayRecoveryStateLock) {
                        if (underlayChangeGeneration.get() != startupGeneration) {
                            false
                        } else {
                            selectedRoute = binding
                            relay = server
                            true
                        }
                    }
                    if (published) {
                        selectedBinding = binding
                        selectedServer = server
                        break
                    }
                    runCatching { server.close() }
                    KszEventLog.record(applicationContext, "mtproto_startup_route_superseded", details = mapOf(
                        "generation" to startupGeneration.toString(),
                        "current_generation" to underlayChangeGeneration.get().toString(),
                    ))
                }
                val binding = selectedBinding ?: throw java.io.IOException("MTPROTO_STARTUP_ROUTE_NOT_SELECTED")
                val server = selectedServer ?: throw java.io.IOException("MTPROTO_STARTUP_RELAY_NOT_CREATED")
                if (binding.route == com.kotestrategyz.core.MtProtoUpstreamRoute.AMNEZIAWG) {
                    awgRouteReadyAtMs = SystemClock.elapsedRealtime()
                }
                server.resetUpstreamCircuitBreaker("${binding.routeName}_connected")
                KszEventLog.record(applicationContext, "mtproto_upstream_route_selected", details = mapOf(
                    "mode" to binding.mode.name, "route" to binding.routeName,
                    "native_tcp_fallback" to binding.allowDirectTcpFallback.toString(),
                ))
                val startupStatePublished = synchronized(underlayRecoveryStateLock) {
                    if (underlayChangeGeneration.get() != startupGeneration) {
                        false
                    } else {
                        prefs.edit()
                            .putBoolean("ksz_mtproto_proxy_running", true)
                            .putBoolean("ksz_mtproto_proxy_healthy", false)
                            .putString(
                                "ksz_mtproto_proxy_state",
                                if (binding.route == com.kotestrategyz.core.MtProtoUpstreamRoute.UNAVAILABLE) "WAITING_FOR_NETWORK" else "STARTING",
                            )
                            .putString(
                                "ksz_mtproto_proxy_error",
                                if (binding.route == com.kotestrategyz.core.MtProtoUpstreamRoute.UNAVAILABLE) "Ожидаем проверенный маршрут до Telegram" else "",
                            )
                            .putInt("ksz_mtproto_proxy_clients", 0)
                            .apply()
                        true
                    }
                }
                KszEventLog.record(applicationContext, "mtproto_relay_started", details = mapOf(
                    "port" to settings.port.toString(), "mode" to binding.mode.name, "route" to binding.routeName,
                ))
                if (startupStatePublished && binding.route != com.kotestrategyz.core.MtProtoUpstreamRoute.UNAVAILABLE) {
                    val probe = runHealthProbe(activeSettings ?: settings)
                    val healthPublished = synchronized(underlayRecoveryStateLock) {
                        if (underlayChangeGeneration.get() != startupGeneration) {
                            false
                        } else {
                            prefs.edit()
                                .putBoolean("ksz_mtproto_proxy_running", relay?.isRunning() == true)
                                .putBoolean("ksz_mtproto_proxy_healthy", probe.passed)
                                .putString(
                                    "ksz_mtproto_proxy_state",
                                    if (probe.passed) "READY" else "DEGRADED",
                                )
                                .putString(
                                    "ksz_mtproto_proxy_error",
                                    if (probe.passed) "" else probe.detail.take(160),
                                )
                                .apply()
                            true
                        }
                    }
                    if (healthPublished) {
                        KszEventLog.record(
                            applicationContext,
                            if (probe.passed) "mtproto_relay_verified" else "mtproto_relay_probe_failed",
                            if (probe.passed) "INFO" else "WARN",
                            mapOf(
                                "duration_ms" to probe.latencyMs.toString(),
                                "detail" to probe.detail.take(100),
                                "route" to binding.routeName,
                            ),
                        )
                    } else {
                        relay?.invalidateUpstreamSessions()
                        KszEventLog.record(applicationContext, "mtproto_startup_probe_superseded", details = mapOf(
                            "generation" to startupGeneration.toString(),
                            "current_generation" to underlayChangeGeneration.get().toString(),
                        ))
                    }
                } else if (startupStatePublished) {
                    KszEventLog.record(applicationContext, "mtproto_relay_waiting_for_verified_route", "WARN", mapOf(
                        "mode" to binding.mode.name,
                        "listener_kept" to "true",
                    ))
                } else {
                    relay?.invalidateUpstreamSessions()
                    KszEventLog.record(applicationContext, "mtproto_startup_state_superseded", details = mapOf(
                        "generation" to startupGeneration.toString(),
                        "current_generation" to underlayChangeGeneration.get().toString(),
                    ))
                }
                startupComplete = true
                if (pendingSelfRepair && selfRepairJob?.isActive != true) {
                    pendingSelfRepair = false
                    selfRepairJob = scope.launch { selfCheckAndRepair() }
                }
                var lastProbeAt = SystemClock.elapsedRealtime()
                var lastClientCount = 0
                while (isActive) {
                    val now = SystemClock.elapsedRealtime()
                    val activeBinding = selectedRoute
                    val desiredMode = readRouteMode(prefs)
                    if (now - lastModeEvaluationAtMs >= com.kotestrategyz.core.MtProtoRelayPowerPolicy.routeModeCheckIntervalMs(relay?.activeClientCount() ?: 0) &&
                        now - lastModeRestartAtMs >= 30_000L &&
                        (activeBinding == null ||
                            activeBinding.mode != desiredMode ||
                            activeBinding.allowDirectTcpFallback != directTcpFallbackEnabled(prefs, desiredMode))) {
                        lastModeEvaluationAtMs = now
                        val candidate = runCatching {
                            relayRestartMutex.withLock {
                                val generation = underlayChangeGeneration.get()
                                val next = buildSelectedRouteBinding(prefs)
                                if (underlayChangeGeneration.get() != generation) {
                                    throw java.io.IOException("MTPROTO_ROUTE_MODE_CHANGE_SUPERSEDED")
                                }
                                restartListener(activeSettings ?: settings, "ROUTE_MODE_CHANGED", next)
                                if (underlayChangeGeneration.get() != generation) {
                                    relay?.invalidateUpstreamSessions()
                                    runCatching { relay?.close() }
                                    relay = null
                                    selectedRoute = null
                                    throw java.io.IOException("MTPROTO_ROUTE_MODE_CHANGE_SUPERSEDED")
                                }
                                selectedRoute = next
                                lastModeRestartAtMs = SystemClock.elapsedRealtime()
                                next
                            }
                        }.getOrNull()
                        if (candidate != null) {
                            KszEventLog.record(applicationContext, "mtproto_route_mode_applied", details = mapOf(
                                "mode" to candidate.mode.name, "route" to candidate.routeName,
                            ))
                            if (candidate.route == com.kotestrategyz.core.MtProtoUpstreamRoute.UNAVAILABLE) {
                                prefs.edit()
                                    .putBoolean("ksz_mtproto_proxy_running", relay?.isRunning() == true)
                                    .putBoolean("ksz_mtproto_proxy_healthy", false)
                                    .putString("ksz_mtproto_proxy_state", "WAITING_FOR_NETWORK")
                                    .putString("ksz_mtproto_proxy_error", "Ожидаем проверенный маршрут до Telegram")
                                    .apply()
                            } else {
                                val modeProbe = runHealthProbe(activeSettings ?: settings, timeoutMillis = 8_000)
                                prefs.edit()
                                    .putBoolean("ksz_mtproto_proxy_healthy", modeProbe.passed)
                                    .putString("ksz_mtproto_proxy_state", if (modeProbe.passed) "READY" else "DEGRADED")
                                    .putString("ksz_mtproto_proxy_error", if (modeProbe.passed) "" else modeProbe.detail.take(160))
                                    .apply()
                            }
                        } else if (activeBinding != null &&
                            (activeBinding.mode != desiredMode ||
                                activeBinding.allowDirectTcpFallback != directTcpFallbackEnabled(prefs, desiredMode))) {
                            relayRestartMutex.withLock {
                                val current = selectedRoute
                                if (current == null ||
                                    current.mode != desiredMode ||
                                    current.allowDirectTcpFallback != directTcpFallbackEnabled(prefs, desiredMode)) {
                                    // Never keep a listener alive with stale transport permissions
                                    // when the user changes the explicit TCP fallback setting.
                                    runCatching { relay?.close() }
                                    relay = null
                                    selectedRoute = null
                                    prefs.edit().putBoolean("ksz_mtproto_proxy_running", false)
                                        .putBoolean("ksz_mtproto_proxy_healthy", false)
                                        .putString("ksz_mtproto_proxy_state", "ROUTE_ERROR")
                                        .putString("ksz_mtproto_proxy_error", "ROUTE_POLICY_RECONFIGURE_FAILED")
                                        .apply()
                                }
                            }
                        }
                    }

                    // AUTO continuously prefers AWG when it returns, but falls back
                    // to a verified physical Network when the AWG route disappears.
                    val currentBinding = selectedRoute
                    if (currentBinding?.mode == com.kotestrategyz.core.MtProtoRouteMode.AUTO &&
                        now - lastAutoRouteEvaluationAtMs >= com.kotestrategyz.core.MtProtoRelayPowerPolicy.autoRouteCheckIntervalMs(relay?.activeClientCount() ?: 0)) {
                        lastAutoRouteEvaluationAtMs = now
                        val candidate = runCatching {
                            relayRestartMutex.withLock {
                                val generation = underlayChangeGeneration.get()
                                val latest = selectedRoute
                                val next = buildSelectedRouteBinding(prefs)
                                if (underlayChangeGeneration.get() != generation) {
                                    throw java.io.IOException("MTPROTO_AUTO_ROUTE_SUPERSEDED")
                                }
                                if (latest?.mode == com.kotestrategyz.core.MtProtoRouteMode.AUTO &&
                                    (next.route != latest.route ||
                                        next.routeIdentity != latest.routeIdentity ||
                                        next.allowDirectTcpFallback != latest.allowDirectTcpFallback ||
                                        next.allowIpv6DirectRoute != latest.allowIpv6DirectRoute)
                                ) {
                                    // Publish the new binding only after its listener starts.
                                    // A network callback may advance the generation while
                                    // restartListener is replacing the old underlay.
                                    restartListener(activeSettings ?: settings, "AUTO_ROUTE_SWITCH", next)
                                    if (underlayChangeGeneration.get() != generation) {
                                        runCatching { relay?.close() }
                                        relay = null
                                        selectedRoute = null
                                        throw java.io.IOException("MTPROTO_AUTO_ROUTE_SUPERSEDED")
                                    }
                                    selectedRoute = next
                                    next to generation
                                } else null
                            }
                        }.onFailure { error ->
                    if (error is CancellationException) throw error
                            if (error.message != "MTPROTO_AUTO_ROUTE_SUPERSEDED") {
                                relayRestartMutex.withLock {
                                    val current = selectedRoute
                                    val currentAwgIsDead = current?.route ==
                                        com.kotestrategyz.core.MtProtoUpstreamRoute.AMNEZIAWG &&
                                        (!hasUsableAwgNetwork() ||
                                            handshakeAge().toLongOrNull()?.let { it <= AWG_HANDSHAKE_MAX_AGE_SECONDS } != true)
                                    if (current?.mode == com.kotestrategyz.core.MtProtoRouteMode.AUTO &&
                                        (relay?.isRunning() != true || currentAwgIsDead)
                                    ) {
                                        runCatching { relay?.close() }
                                        relay = null
                                        selectedRoute = null
                                        prefs.edit()
                                            .putBoolean("ksz_mtproto_proxy_running", false)
                                            .putBoolean("ksz_mtproto_proxy_healthy", false)
                                            .putString("ksz_mtproto_proxy_state", "ROUTE_ERROR")
                                            .putString("ksz_mtproto_proxy_error", "AUTO_ROUTE_SWITCH_FAILED")
                                            .putString(
                                                "ksz_mtproto_last_transition_reason",
                                                "Автоматическое переключение не удалось; релей остановлен до следующей успешной проверки сети.",
                                            )
                                            .apply()
                                        KszEventLog.record(applicationContext, "mtproto_auto_route_switch_failed", "WARN",
                                            mapOf("error" to (error.message ?: error.javaClass.simpleName).take(100)))
                                    }
                                }
                            }
                        }.getOrNull()
                        if (candidate != null) {
                            val (switchedBinding, switchedGeneration) = candidate
                            prefs.edit()
                                .putString(
                                    "ksz_mtproto_last_transition_reason",
                                    if (currentBinding.routeName == switchedBinding.routeName) {
                                        "Автоматическая проверка изменила параметры маршрута."
                                    } else {
                                        "Автоматически выбран другой доступный маршрут: ${currentBinding.routeName} → ${switchedBinding.routeName}."
                                    },
                                )
                                .apply()
                            KszEventLog.record(applicationContext, "mtproto_auto_route_switched", "WARN", mapOf(
                                "from" to currentBinding.routeName, "to" to switchedBinding.routeName,
                            ))
                            if (switchedBinding.route == com.kotestrategyz.core.MtProtoUpstreamRoute.UNAVAILABLE) {
                                if (underlayChangeGeneration.get() == switchedGeneration &&
                                    selectedRoute === switchedBinding
                                ) {
                                    prefs.edit()
                                        .putBoolean("ksz_mtproto_proxy_running", relay?.isRunning() == true)
                                        .putBoolean("ksz_mtproto_proxy_healthy", false)
                                        .putString("ksz_mtproto_proxy_state", "WAITING_FOR_NETWORK")
                                        .putString("ksz_mtproto_proxy_error", "Ожидаем проверенный маршрут до Telegram")
                                        .apply()
                                }
                            } else {
                                val switchedProbe = runHealthProbe(activeSettings ?: settings, timeoutMillis = 8_000)
                                if (underlayChangeGeneration.get() == switchedGeneration &&
                                    selectedRoute === switchedBinding
                                ) {
                                    prefs.edit()
                                        .putBoolean("ksz_mtproto_proxy_healthy", switchedProbe.passed)
                                        .putString("ksz_mtproto_proxy_state", if (switchedProbe.passed) "READY" else "DEGRADED")
                                        .putString("ksz_mtproto_proxy_error", if (switchedProbe.passed) "" else switchedProbe.detail.take(160))
                                        .apply()
                                } else {
                                    KszEventLog.record(applicationContext, "mtproto_auto_route_probe_superseded", details = mapOf(
                                        "generation" to switchedGeneration.toString(),
                                        "current_generation" to underlayChangeGeneration.get().toString(),
                                        "route" to switchedBinding.routeName,
                                    ))
                                }
                            }
                        }
                    }
                    if (relay?.isRunning() != true) {
                        relayRestartMutex.withLock {
                            val current = selectedRoute
                            if (relay?.isRunning() != true && current?.awaitUpstreamReady?.invoke() == true) {
                                restartListener(activeSettings ?: settings, "WATCHDOG_LISTENER_DOWN", current)
                            }
                        }
                    }
                    val clientCount = relay?.activeClientCount() ?: 0
                    if (clientCount != lastClientCount) {
                        prefs.edit().putInt("ksz_mtproto_proxy_clients", clientCount).apply()
                        lastClientCount = clientCount
                    }
                    if (SystemClock.elapsedRealtime() - lastProbeAt >= com.kotestrategyz.core.MtProtoRelayPowerPolicy.healthProbeIntervalMs(clientCount)) {
                        lastProbeAt = SystemClock.elapsedRealtime()
                        if (isPhysicalUnderlayInvalidationPending(selectedRoute)) {
                            KszEventLog.record(applicationContext, "mtproto_health_probe_deferred", "INFO", mapOf(
                                "reason" to "physical_network_loss_grace_window",
                                "window_ms" to "3000",
                            ))
                        } else if (selectedRoute?.route == com.kotestrategyz.core.MtProtoUpstreamRoute.UNAVAILABLE) {
                            prefs.edit()
                                .putBoolean("ksz_mtproto_proxy_running", relay?.isRunning() == true)
                                .putBoolean("ksz_mtproto_proxy_healthy", false)
                                .putString("ksz_mtproto_proxy_state", "WAITING_FOR_NETWORK")
                                .putString("ksz_mtproto_proxy_error", "Ожидаем проверенный маршрут до Telegram")
                                .apply()
                        } else {
                            val health = runHealthProbe(activeSettings ?: settings)
                            prefs.edit()
                                .putBoolean("ksz_mtproto_proxy_healthy", health.passed)
                                .putString("ksz_mtproto_proxy_state", if (health.passed) "READY" else "DEGRADED")
                                .putString("ksz_mtproto_proxy_error", if (health.passed) "" else health.detail.take(160))
                                .apply()
                        }
                    }
                    delay(com.kotestrategyz.core.MtProtoRelayPowerPolicy.loopDelayMs(clientCount))
                }
            }.onFailure {
                val reason = it.message ?: it.javaClass.simpleName
                PreferenceManager.getDefaultSharedPreferences(applicationContext).edit()
                    .putBoolean("ksz_mtproto_proxy_healthy", false)
                    .putString("ksz_mtproto_proxy_state", "FAILED")
                    .putString("ksz_mtproto_proxy_error", reason.take(160))
                    .apply()
                KszEventLog.record(applicationContext, "mtproto_relay_failed", "ERROR", mapOf("reason" to reason.take(120)))
            }
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        startJob?.cancel()
        startJob = null
        runCatching { relay?.close() }
        relay = null
        activeSettings = null
        val connectivity = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager
        networkCallback?.let { callback -> runCatching { connectivity?.unregisterNetworkCallback(callback) } }
        networkCallback = null
        PreferenceManager.getDefaultSharedPreferences(applicationContext).edit()
            .putBoolean("ksz_mtproto_proxy_running", false)
            .putBoolean("ksz_mtproto_proxy_healthy", false)
            .putString("ksz_mtproto_proxy_state", "STOPPED")
            .putInt("ksz_mtproto_proxy_clients", 0)
            .apply()
        KszEventLog.record(applicationContext, "mtproto_relay_stopped")
        scope.cancel()
        awgAutoRouteProbeExecutor.shutdownNow()
        physicalAutoRouteProbeExecutor.shutdownNow()
        super.onDestroy()
    }

    /** Excludes VPN transports so recovery reacts only to Wi-Fi/cellular/Ethernet changes. */
    private fun underlayDetails(caps: NetworkCapabilities): Pair<String, Boolean> {
        val kind = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cell"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            else -> "unknown"
        }
        return kind to caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private fun isPhysicalUnderlay(caps: NetworkCapabilities): Boolean {
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    /**
     * Read VpnTransportInfo.sessionId reflectively: compileSdk 34 does not expose
     * the concrete VpnTransportInfo type on every supported build toolchain.
     * On Android 10+ NetworkCapabilities.transportInfo is available.
     */
    private fun vpnSessionId(caps: NetworkCapabilities): String? {
        val info = caps.transportInfo ?: return null
        return runCatching {
            info.javaClass.getMethod("getSessionId").invoke(info) as? String
        }.getOrNull()
    }

    /**
     * Resolve relay endpoints using the exact AWG Android Network, not the
     * process default resolver. DNS is performed before the TCP socket exists,
     * so binding the later socket alone cannot constrain the DNS request.
     * Fail closed when the AWG network is missing or ambiguous.
     */
    private fun resolveAwgHost(host: String): Array<java.net.InetAddress> {
        val network = findAwgVpnNetwork()
            ?: throw java.net.UnknownHostException("AWG_VPN_NETWORK_UNAVAILABLE_FOR_DNS")
        if (!AmneziaWgController.isTunnelUp()) {
            throw java.net.UnknownHostException("AWG_TUNNEL_NOT_UP_FOR_DNS")
        }
        var lastError: Exception? = null
        for (attempt in 1..3) {
            try {
                val addresses = network.getAllByName(host)
                if (addresses.isEmpty()) throw java.net.UnknownHostException("AWG_DNS_EMPTY_RESPONSE")
                if (!AmneziaWgController.isTunnelUp() || findAwgVpnNetwork() != network) {
                    throw java.net.UnknownHostException("AWG_NETWORK_CHANGED_DURING_DNS")
                }
                KszEventLog.record(this, "mtproto_awg_dns_resolved", details = mapOf(
                    "endpoint" to host,
                    "address_count" to addresses.size.toString(),
                    "network" to "kszawg",
                    "attempt" to attempt.toString(),
                ))
                return addresses
            } catch (error: Exception) {
                lastError = error
                if (attempt < 3 && AmneziaWgController.isTunnelUp() && findAwgVpnNetwork() == network) {
                    try { Thread.sleep(250L * attempt) } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw java.net.UnknownHostException("AWG_DNS_RETRY_INTERRUPTED")
                    }
                } else break
            }
        }
        KszEventLog.record(this, "mtproto_awg_dns_failed", "WARN", mapOf(
            "endpoint" to host,
            "reason" to (lastError?.javaClass?.simpleName ?: "UnknownHostException"),
            "attempts" to "3",
        ))
        throw java.net.UnknownHostException("AWG_DNS_FAILED")
    }

    private fun prepareAwgSocket(socket: java.net.Socket): Boolean {
        // The TUN can disappear between AUTO candidate admission and socket bind.
        // Treat that as transient: re-check readiness three times at 500 ms intervals
        // before reporting a route failure. No Telegram host/IP failure is cached.
        var selectedAwgNetwork: Network? = null
        for (attempt in 1..PRE_BIND_RETRY_ATTEMPTS) {
            val ready = awaitAwgReadyForCandidateProbe(PRE_BIND_READINESS_WINDOW_MS)
            val candidate = if (ready && AmneziaWgController.isTunnelUp()) findAwgVpnNetwork() else null
            if (candidate != null && AmneziaWgController.isTunnelUp() && findAwgVpnNetwork() == candidate) {
                selectedAwgNetwork = candidate
                break
            }
            if (attempt < PRE_BIND_RETRY_ATTEMPTS) {
                KszEventLog.record(this, "mtproto_awg_pre_bind_retry_scheduled", "WARN", mapOf(
                    "attempt" to attempt.toString(),
                    "next_attempt" to (attempt + 1).toString(),
                    "delay_ms" to PRE_BIND_RETRY_DELAY_MS.toString(),
                    "reason" to if (!AmneziaWgController.isTunnelUp()) "awg_tunnel_not_up" else "awg_route_not_ready",
                ))
                try { Thread.sleep(PRE_BIND_RETRY_DELAY_MS) } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return false
                }
            }
        }
        val awgNetwork = selectedAwgNetwork
        if (awgNetwork == null) {
            recordRouteFailure(
                if (!AmneziaWgController.isTunnelUp()) "awg_tunnel_not_up" else "awg_route_not_ready",
                "pre_bind",
                mapOf("retry_attempts" to PRE_BIND_RETRY_ATTEMPTS.toString()),
            )
            return false
        }
        if (!AmneziaWgController.isTunnelUp() || findAwgVpnNetwork() != awgNetwork) {
            recordRouteFailure("awg_tunnel_or_vpn_network_lost", "pre_bind")
            return false
        }
        val manager = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager
        val selectedCaps = manager?.getNetworkCapabilities(awgNetwork)
        val bindingStage = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            selectedCaps != null && vpnSessionId(selectedCaps) == "kszawg") {
            "exact_awg_network"
        } else {
            "single_vpn_fallback"
        }
        for (attempt in 1..3) {
            try {
                awgNetwork.bindSocket(socket)
                if (!AmneziaWgController.isTunnelUp() || findAwgVpnNetwork() != awgNetwork) {
                    recordRouteFailure("awg_network_changed_during_bind", "post_bind")
                    return false
                }
                KszEventLog.record(this, "mtproto_awg_socket_bound", details = mapOf(
                    "stage" to bindingStage,
                    "session" to (if (bindingStage == "exact_awg_network") "kszawg" else "single_vpn_candidate"),
                    "vpn_candidates" to "1",
                    "attempt" to attempt.toString(),
                ))
                return true
            } catch (error: Exception) {
                val insideStartupWindow = awgRouteReadyAtMs > 0L &&
                    SystemClock.elapsedRealtime() - awgRouteReadyAtMs <= 3_000L
                if (attempt < 3 && insideStartupWindow) {
                    KszEventLog.record(this, "mtproto_awg_socket_bind_retry", "WARN", mapOf(
                        "attempt" to attempt.toString(),
                        "reason" to error.javaClass.simpleName,
                        "stage" to "bind",
                    ))
                    try { Thread.sleep(150L) } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return false
                    }
                    continue
                }
                // Fail closed: never connect first and verify the source afterwards.
                recordRouteFailure(error.javaClass.simpleName, "bind", mapOf("attempt" to attempt.toString()))
                return false
            }
        }
        return false
    }

    private fun verifyAwgSocketSource(socket: java.net.Socket): Boolean {
        val source = socket.localAddress
        val sourceText = source?.hostAddress ?: "unknown"
        val manager = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (manager == null) {
            recordRouteFailure("connectivity_manager_unavailable", "post_connect", mapOf("source" to sourceText))
            return false
        }
        @Suppress("DEPRECATION")
        val vpnNetworks = manager.allNetworks.mapNotNull { network ->
            val caps = manager.getNetworkCapabilities(network) ?: return@mapNotNull null
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) network to caps else null
        }
        val exactMatches = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            vpnNetworks.filter { (_, caps) -> vpnSessionId(caps) == "kszawg" }
        } else emptyList()
        val awgNetwork = when {
            exactMatches.size == 1 -> exactMatches.single().first
            exactMatches.size > 1 -> null
            vpnNetworks.size == 1 && AmneziaWgController.isTunnelUp() -> vpnNetworks.single().first
            else -> null
        }
        if (awgNetwork == null) {
            recordRouteFailure("awg_vpn_network_not_unique", "post_connect", mapOf(
                "source" to sourceText, "vpn_candidates" to vpnNetworks.size.toString()
            ))
            return false
        }
        val vpnIpv4Addresses = manager.getLinkProperties(awgNetwork)?.linkAddresses.orEmpty()
            .map { it.address }
            .filterIsInstance<java.net.Inet4Address>()
            .distinct()
        val addressCount = vpnIpv4Addresses.size.toString()
        if (vpnIpv4Addresses.isEmpty()) {
            recordRouteFailure("vpn_ipv4_addresses_unavailable", "post_connect", mapOf(
                "source" to sourceText, "vpn_address_count" to addressCount
            ))
            return false
        }
        if (source !is java.net.Inet4Address || source.isAnyLocalAddress || source.isLoopbackAddress) {
            recordRouteFailure("source_not_ipv4", "post_connect", mapOf(
                "source" to sourceText, "vpn_address_count" to addressCount
            ))
            return false
        }
        val verified = vpnIpv4Addresses.any { it == source }
        if (verified) {
            KszEventLog.record(this, "mtproto_awg_socket_source_verified", details = mapOf(
                "source" to sourceText, "vpn_address_count" to addressCount
            ))
        } else {
            recordRouteFailure("vpn_socket_source_mismatch", "post_connect", mapOf(
                "source" to sourceText, "vpn_address_count" to addressCount
            ))
        }
        return verified
    }

    private fun recordRouteFailure(reason: String, stage: String, extra: Map<String, String> = emptyMap()) {
        PreferenceManager.getDefaultSharedPreferences(applicationContext).edit()
            .putBoolean("ksz_mtproto_proxy_healthy", false)
            .putString("ksz_mtproto_proxy_state", "ROUTE_ERROR")
            .putString("ksz_mtproto_proxy_error", reason)
            .apply()
        KszEventLog.record(this, "mtproto_awg_socket_route_failed", "ERROR", mapOf("reason" to reason, "stage" to stage) + extra)
    }

    /** Build one immutable routing binding so DNS and every socket use the same Android Network. */
    private fun directTcpFallbackEnabled(
        prefs: android.content.SharedPreferences,
        mode: com.kotestrategyz.core.MtProtoRouteMode,
    ): Boolean = mode != com.kotestrategyz.core.MtProtoRouteMode.DIRECT_WSS &&
        prefs.getBoolean("ksz_mtproto_direct_tcp_fallback_opt_in", false)

    private fun readRouteMode(prefs: android.content.SharedPreferences): com.kotestrategyz.core.MtProtoRouteMode =
        prefs.getString("ksz_mtproto_route_mode", com.kotestrategyz.core.MtProtoRouteMode.DEFAULT.name)
            ?.let { raw -> runCatching { com.kotestrategyz.core.MtProtoRouteMode.valueOf(raw.trim().uppercase()) }.getOrNull() }
            ?: com.kotestrategyz.core.MtProtoRouteMode.DEFAULT

    private fun directUnavailableRemainingMs(prefs: android.content.SharedPreferences): Long {
        val wallUntil = prefs.getLong("ksz_mtproto_direct_unavailable_until_wall", 0L)
        val remaining = (wallUntil - System.currentTimeMillis()).coerceAtLeast(0L)
        if (wallUntil != 0L && remaining == 0L) {
            prefs.edit()
                .putBoolean("ksz_mtproto_direct_unavailable", false)
                .remove("ksz_mtproto_direct_unavailable_until_wall")
                .apply()
        }
        return remaining
    }

    private fun buildSelectedRouteBinding(prefs: android.content.SharedPreferences): SelectedRouteBinding {
        val mode = readRouteMode(prefs)
        val currentBinding = selectedRoute
        if (currentBinding?.mode == mode && isPhysicalUnderlayInvalidationPending(currentBinding)) {
            KszEventLog.record(this, "mtproto_route_selection_deferred", "WARN", mapOf(
                "mode" to mode.name,
                "route" to currentBinding.routeName,
                "network_handle" to (currentBinding.networkHandle?.toString() ?: "unknown"),
                "reason" to "physical_network_loss_grace_window",
                "window_ms" to "3000",
            ))
            return currentBinding
        }
        val connectivity = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: throw java.io.IOException("MTPROTO_CONNECTIVITY_MANAGER_UNAVAILABLE")
        val awgNetworkReady = prefs.getBoolean("ksz_mtproto_awg_routes_all_ipv4", false) &&
            AmneziaWgController.isRunning() && hasUsableAwgNetwork()
        val handshake = handshakeAge()
        // A fresh peer handshake proves only that AWG's control plane responded.
        // AUTO additionally requires a real TCP/443 connection through the selected
        // Network, with its source address verified before that route is admitted.
        val handshakeFresh = handshake.toLongOrNull()?.let { it <= AWG_HANDSHAKE_MAX_AGE_SECONDS } == true
        val awgVpnNetwork = if (awgNetworkReady) findAwgVpnNetwork() else null
        val awgIdentityReady = awgNetworkReady &&
            (mode != com.kotestrategyz.core.MtProtoRouteMode.AUTO || (handshakeFresh && awgVpnNetwork != null))
        if (mode == com.kotestrategyz.core.MtProtoRouteMode.AUTO && awgNetworkReady && !awgIdentityReady) {
            KszEventLog.record(this, "mtproto_awg_route_not_ready", "WARN", mapOf(
                "reason" to if (!handshakeFresh) "peer_handshake_not_fresh" else "awg_vpn_network_not_ready",
                "handshake_age_s" to handshake,
                "fallback" to "validated_physical_network_only",
            ))
        }
        val stickyDirectHandle = selectedRoute
            ?.takeIf {
                it.route == com.kotestrategyz.core.MtProtoUpstreamRoute.PHYSICAL_NETWORK &&
                    it.mode == mode &&
                    it.routeIdentity.startsWith("physical:")
            }
            ?.routeIdentity
            ?.substringAfter("physical:")
            ?.toLongOrNull()
        val physicalSelection = runCatching {
            MtProtoPhysicalNetworkRoute.selectDefaultValidated(connectivity, stickyDirectHandle)
        }
        val physical = physicalSelection.getOrNull()
        if (physical == null) {
            val failure = physicalSelection.exceptionOrNull()
            val reason = failure?.message?.takeIf {
                it == "MTPROTO_DIRECT_NETWORK_UNAVAILABLE"
            } ?: (failure?.javaClass?.simpleName ?: "unknown")
            KszEventLog.record(this, "mtproto_direct_network_selection_failed", "WARN", mapOf(
                "reason" to reason,
                "mode" to mode.name,
            ))
        }
        val physicalReady = physical?.isReady() == true
        val directCooldownRemainingMs = directUnavailableRemainingMs(prefs)
        var autoProbeWinner: com.kotestrategyz.core.MtProtoUpstreamRoute? = null
        if (mode == com.kotestrategyz.core.MtProtoRouteMode.AUTO) {
            val probeStarted = SystemClock.elapsedRealtime()
            if (directCooldownRemainingMs > 0L && physicalReady) {
                KszEventLog.record(this, "mtproto_auto_direct_probe_suppressed", "WARN", mapOf(
                    "retry_in_ms" to directCooldownRemainingMs.toString(),
                    "network_handle" to (physical?.networkIdentity ?: "unavailable"),
                    "reason" to "direct_tcp_unavailable_cooldown",
                ))
            }
            autoProbeWinner = when {
                awgIdentityReady && physicalReady -> {
                    if (directCooldownRemainingMs > 0L) {
                        val passed = runAutoRouteProbe(com.kotestrategyz.core.MtProtoUpstreamRoute.AMNEZIAWG) {
                            probeAutoCandidate(awgVpnNetwork!!) {
                                handshakeFresh && AmneziaWgController.isTunnelUp() &&
                                    findAwgVpnNetwork() == awgVpnNetwork &&
                                    handshakeAge().toLongOrNull()?.let { it <= AWG_HANDSHAKE_MAX_AGE_SECONDS } == true
                            }
                        } == true
                        if (passed) com.kotestrategyz.core.MtProtoUpstreamRoute.AMNEZIAWG else null
                    } else raceAutoRouteCandidates(awgVpnNetwork!!, physical!!, handshakeFresh)
                }
                awgIdentityReady -> {
                    val passed = runAutoRouteProbe(com.kotestrategyz.core.MtProtoUpstreamRoute.AMNEZIAWG) {
                        probeAutoCandidate(awgVpnNetwork!!) {
                            handshakeFresh && AmneziaWgController.isTunnelUp() &&
                                findAwgVpnNetwork() == awgVpnNetwork &&
                                handshakeAge().toLongOrNull()?.let { it <= AWG_HANDSHAKE_MAX_AGE_SECONDS } == true
                        }
                    } == true
                    if (passed) com.kotestrategyz.core.MtProtoUpstreamRoute.AMNEZIAWG else null
                }
                physicalReady -> {
                    val candidate = physical!!
                    if (directCooldownRemainingMs > 0L) {
                        null
                    } else if (runAutoRouteProbe(com.kotestrategyz.core.MtProtoUpstreamRoute.PHYSICAL_NETWORK) {
                        probeAutoCandidate(candidate, candidate::isReady)
                    } == true) {
                        com.kotestrategyz.core.MtProtoUpstreamRoute.PHYSICAL_NETWORK
                    } else null
                }
                else -> null
            }
            // A failed TCP/DNS candidate probe is inconclusive while the exact bound
            // Network and its route-specific readiness proof remain valid.
            if (autoProbeWinner == null) {
                val current = selectedRoute?.takeIf { it.mode == com.kotestrategyz.core.MtProtoRouteMode.AUTO }
                val retained = current?.let {
                    com.kotestrategyz.core.MtProtoRouteModePolicy.retainCurrentAutoRoute(
                        currentRoute = it.route,
                        currentRouteIdentity = it.routeIdentity,
                        // Handshake + Network identity are control-plane evidence, not proof of TCP data-plane reachability.
                        awgNetworkReady = current.route != com.kotestrategyz.core.MtProtoUpstreamRoute.AMNEZIAWG && awgIdentityReady,
                        awgRouteIdentity = awgVpnNetwork?.let { network -> "awg:${network.networkHandle}" },
                        physicalNetworkReady = physicalReady && directCooldownRemainingMs <= 0L,
                        physicalRouteIdentity = physical?.let { network -> "physical:${network.networkIdentity}" },
                    )
                }
                if (retained != null) {
                    autoProbeWinner = retained
                    KszEventLog.record(this, "mtproto_auto_route_retained_after_probe_failure", "WARN", mapOf(
                        "route" to retained.name.lowercase(),
                        "reason" to "current_network_still_ready",
                        "probe_result" to "no_candidate_confirmed",
                    ))
                }
            }
            if (awgIdentityReady || physicalReady) {
                KszEventLog.record(this, "mtproto_auto_route_probe_completed",
                    if (autoProbeWinner == null) "WARN" else "INFO", mapOf(
                        "winner" to (autoProbeWinner?.name?.lowercase() ?: "none"),
                        "awg_candidate" to awgIdentityReady.toString(),
                        "physical_candidate" to physicalReady.toString(),
                        "duration_ms" to (SystemClock.elapsedRealtime() - probeStarted).toString(),
                    ))
            }
        }
        // A TCP/443 success is only a route-selection signal, not Telegram resPQ proof.
        // If every route-bound data-plane probe fails, do not promote an unverified
        // candidate. The UNAVAILABLE binding below keeps the loopback listener alive
        // in WAITING_FOR_NETWORK until a later probe verifies a route.
        if (mode == com.kotestrategyz.core.MtProtoRouteMode.AUTO && autoProbeWinner == null) {
            KszEventLog.record(this, "mtproto_auto_route_probe_exhausted", "WARN", mapOf(
                "awg_candidate" to awgIdentityReady.toString(),
                "physical_candidate" to physicalReady.toString(),
                "data_plane_verified" to "false",
                "reason" to "all_candidate_probes_failed",
                "listener_policy" to "waiting_for_verified_route",
            ))
        }
        val selectedAutoRoute = autoProbeWinner
        val awgRouteAdmitted = if (mode == com.kotestrategyz.core.MtProtoRouteMode.AUTO) {
            selectedAutoRoute == com.kotestrategyz.core.MtProtoUpstreamRoute.AMNEZIAWG
        } else awgIdentityReady
        val physicalRouteAdmitted = if (mode == com.kotestrategyz.core.MtProtoRouteMode.AUTO) {
            selectedAutoRoute == com.kotestrategyz.core.MtProtoUpstreamRoute.PHYSICAL_NETWORK
        } else physicalReady
        val decision = com.kotestrategyz.core.MtProtoRouteModePolicy.select(
            mode,
            com.kotestrategyz.core.MtProtoRouteAvailability(
                awgNetworkReady = awgRouteAdmitted,
                physicalNetworkValidated = physicalRouteAdmitted,
                physicalNetworkBindingVerified = physical != null,
            ),
        )
        // AUTO prefers AWG only after its bound TCP probe succeeds. The route
        // race probes candidates; Telegram client sockets use only the winner.
        val fallbackNetworkMode = if (decision == com.kotestrategyz.core.MtProtoUpstreamRoute.AMNEZIAWG) {
            com.kotestrategyz.core.MtProtoNetworkMode.AMNEZIAWG
        } else {
            com.kotestrategyz.core.MtProtoNetworkMode.PHYSICAL_NETWORK
        }
        val directTcpAllowed = mode != com.kotestrategyz.core.MtProtoRouteMode.DIRECT_WSS &&
            com.kotestrategyz.core.MtProtoFallbackPolicy.canAttempt(
            com.kotestrategyz.core.MtProtoFallbackAvailability(
                mode = fallbackNetworkMode,
                physicalNetworkValidated = physicalReady,
                awgTunnelReady = awgIdentityReady,
                allowDirectTcp = directTcpFallbackEnabled(prefs, mode),
                physicalNetworkBindingVerified = physical != null,
            ),
            com.kotestrategyz.core.MtProtoFallbackRoute.DIRECT_TCP,
        )
        val binding = when (decision) {
            com.kotestrategyz.core.MtProtoUpstreamRoute.AMNEZIAWG -> SelectedRouteBinding(
                mode = mode,
                route = decision,
                routeName = "awg",
                routeIdentity = "awg:${awgVpnNetwork?.networkHandle ?: "unavailable"}",
                prepareSocket = { socket -> prepareAwgSocket(socket) },
                verifyConnected = { socket -> verifyAwgSocketSource(socket) },
                resolveHost = { host -> resolveAwgHost(host) },
                awaitUpstreamReady = { awaitAwgReadyForCandidateProbe() },
                allowDirectTcpFallback = directTcpAllowed,
                allowIpv6DirectRoute = false,
            )
            com.kotestrategyz.core.MtProtoUpstreamRoute.PHYSICAL_NETWORK -> {
                val selected = physical ?: throw java.io.IOException("MTPROTO_DIRECT_NETWORK_UNAVAILABLE")
                val selectionDetails = selected.diagnosticDetails()
                val ipv6Supported = selected.supportsIpv6()
                val selectionSignature = listOf(
                    selectionDetails["network_handle"],
                    selectionDetails["transport"],
                    selectionDetails["validated"],
                    ipv6Supported.toString(),
                ).joinToString("|")
                if (lastDirectNetworkSelectionSignature.getAndSet(selectionSignature) != selectionSignature) {
                    KszEventLog.record(
                        this,
                        "mtproto_direct_network_selected",
                        details = selectionDetails + mapOf("ipv6_supported" to ipv6Supported.toString()),
                    )
                }
                SelectedRouteBinding(
                    mode = mode,
                    route = decision,
                    routeName = if (mode == com.kotestrategyz.core.MtProtoRouteMode.DIRECT_WSS) "direct_wss" else "direct",
                    routeIdentity = "physical:${selected.networkIdentity}",
                    prepareSocket = { socket ->
                        val bound = selected.bindSocket(socket)
                        KszEventLog.record(this,
                            if (bound) "mtproto_direct_socket_bound" else "mtproto_direct_socket_bind_failed",
                            if (bound) "INFO" else "WARN",
                            selected.diagnosticDetails())
                        bound
                    },
                    verifyConnected = { socket ->
                        val verified = runCatching { selected.verifySocketSource(socket) }.getOrDefault(false)
                        KszEventLog.record(this,
                            if (verified) "mtproto_direct_source_verified" else "mtproto_direct_source_rejected",
                            if (verified) "INFO" else "WARN",
                            selected.diagnosticDetails() + mapOf(
                                "address_family" to if (socket.inetAddress is java.net.Inet6Address) "ipv6" else "ipv4",
                            ))
                        verified
                    },
                    resolveHost = { host -> selected.resolveHost(host) },
                    awaitUpstreamReady = { selected.isReady() },
                    allowDirectTcpFallback = directTcpAllowed,
                    allowIpv6DirectRoute = ipv6Supported,
                )
            }
            com.kotestrategyz.core.MtProtoUpstreamRoute.UNAVAILABLE -> {
                if (mode != com.kotestrategyz.core.MtProtoRouteMode.AUTO) {
                    throw java.io.IOException(
                        when (mode) {
                            com.kotestrategyz.core.MtProtoRouteMode.AWG_ONLY -> "MTPROTO_AWG_ROUTE_UNAVAILABLE"
                            com.kotestrategyz.core.MtProtoRouteMode.DIRECT_ONLY,
                            com.kotestrategyz.core.MtProtoRouteMode.DIRECT_WSS -> "MTPROTO_DIRECT_ROUTE_UNAVAILABLE"
                            com.kotestrategyz.core.MtProtoRouteMode.AUTO -> "MTPROTO_NO_VERIFIED_ROUTE_AVAILABLE"
                        }
                    )
                }
                SelectedRouteBinding(
                    mode = mode,
                    route = com.kotestrategyz.core.MtProtoUpstreamRoute.UNAVAILABLE,
                    routeName = "waiting",
                    routeIdentity = "unavailable:AUTO",
                    prepareSocket = { false },
                    verifyConnected = { false },
                    resolveHost = { throw java.io.IOException("MTPROTO_NO_VERIFIED_ROUTE_AVAILABLE") },
                    awaitUpstreamReady = { false },
                    allowDirectTcpFallback = false,
                    allowIpv6DirectRoute = false,
                )
            }
        }
        return binding
    }

    private suspend fun selfCheckAndRepair() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
        val mode = readRouteMode(prefs)
        // A self-check belongs to the underlay snapshot on which it started.
        // Network callbacks supersede it even when its probe/restart is still running.
        val recoveryGeneration = underlayChangeGeneration.get()
        fun isCurrentGeneration(): Boolean =
            underlayChangeGeneration.get() == recoveryGeneration
        fun recordSuperseded(stage: String) {
            KszEventLog.record(applicationContext, "mtproto_self_repair_superseded", details = mapOf(
                "generation" to recoveryGeneration.toString(),
                "current_generation" to underlayChangeGeneration.get().toString(),
                "stage" to stage,
            ))
        }
        val started = synchronized(underlayRecoveryStateLock) {
            if (!isCurrentGeneration()) {
                false
            } else {
                prefs.edit()
                    .putBoolean("ksz_mtproto_proxy_healthy", false)
                    .putString("ksz_mtproto_proxy_state", "RECOVERING")
                    .putString("ksz_mtproto_proxy_error", "Самопроверка MTProto")
                    .apply()
                true
            }
        }
        if (!started) {
            recordSuperseded("start")
            return
        }
        KszEventLog.record(applicationContext, "mtproto_self_check_started", details = mapOf(
            "mode" to mode.name, "recovery_generation" to recoveryGeneration.toString(),
        ))
        try {
            val binding = buildSelectedRouteBinding(prefs)
            if (!isCurrentGeneration()) {
                recordSuperseded("route_selection")
                return
            }
            val settings = MtProtoProxySettings(secretHex = loadRelaySecret(prefs))
            val current = selectedRoute
            if (binding.route == com.kotestrategyz.core.MtProtoUpstreamRoute.UNAVAILABLE) {
                val needsReplacement = relay?.isRunning() != true ||
                    current?.route != com.kotestrategyz.core.MtProtoUpstreamRoute.UNAVAILABLE
                if (needsReplacement) {
                    val installed = relayRestartMutex.withLock {
                        if (!isCurrentGeneration()) false else {
                            restartListener(settings, "SELF_CHECK_WAITING_FOR_ROUTE", binding)
                            selectedRoute = binding
                            true
                        }
                    }
                    if (!installed) {
                        recordSuperseded("waiting_listener_restart")
                        return
                    }
                } else {
                    relay?.setWaitingForNetwork(true)
                }
                if (!isCurrentGeneration()) {
                    recordSuperseded("waiting_route_publish")
                    return
                }
                prefs.edit()
                    .putBoolean("ksz_mtproto_proxy_running", relay?.isRunning() == true)
                    .putBoolean("ksz_mtproto_proxy_healthy", false)
                    .putString("ksz_mtproto_proxy_state", "WAITING_FOR_NETWORK")
                    .putString("ksz_mtproto_proxy_error", "Ожидаем проверенный маршрут до Telegram")
                    .apply()
                KszEventLog.record(applicationContext, "mtproto_self_check_waiting_for_verified_route", "WARN", mapOf(
                    "listener_kept" to "true",
                    "generation" to recoveryGeneration.toString(),
                ))
                return
            }
            // Upstream reachability is not listener health. If the local SOCKS
            // listener is still alive on the same verified route, probe it in
            // place and keep accepting clients even when Telegram is unreachable.
            // Restart only when the listener is actually down or its route policy
            // no longer matches the selected binding.
            // Reuse a live listener only when its captured Android Network and IP-family policy still match.
            val currentListenerMatches = relay?.isRunning() == true &&
                current != null &&
                current.mode == binding.mode &&
                current.routeName == binding.routeName &&
                current.routeIdentity == binding.routeIdentity &&
                current.allowDirectTcpFallback == binding.allowDirectTcpFallback &&
                current.allowIpv6DirectRoute == binding.allowIpv6DirectRoute
            if (currentListenerMatches) {
                val currentProbe = runHealthProbe(settings, timeoutMillis = 10_000)
                if (!isCurrentGeneration()) {
                    recordSuperseded("existing_route_probe")
                    return
                }
                val published = synchronized(underlayRecoveryStateLock) {
                    if (!isCurrentGeneration()) {
                        false
                    } else {
                        prefs.edit()
                            .putBoolean("ksz_mtproto_proxy_running", relay?.isRunning() == true)
                            .putBoolean("ksz_mtproto_proxy_healthy", currentProbe.passed)
                            .putString("ksz_mtproto_proxy_state", if (currentProbe.passed) "READY" else "DEGRADED")
                            .putString("ksz_mtproto_proxy_error", if (currentProbe.passed) "" else currentProbe.detail.take(160))
                            .apply()
                        true
                    }
                }
                if (!published) {
                    recordSuperseded("existing_route_publish")
                    return
                }
                KszEventLog.record(applicationContext,
                    if (currentProbe.passed) "mtproto_self_check_passed" else "mtproto_self_check_upstream_unavailable",
                    if (currentProbe.passed) "INFO" else "WARN",
                    mapOf(
                        "mode" to binding.mode.name, "route" to binding.routeName,
                        "duration_ms" to currentProbe.latencyMs.toString(),
                        "detail" to currentProbe.detail.take(120),
                        "listener_kept" to "true",
                    ))
                return
            }

            val restarted = relayRestartMutex.withLock {
                if (!isCurrentGeneration()) {
                    false
                } else {
                    restartListener(settings, "SELF_DIAGNOSTIC_REPAIR", binding)
                    activeSettings = settings
                    if (!isCurrentGeneration()) {
                        // A newer callback may have invalidated the old relay just
                        // before this stale replacement was installed.
                        relay?.invalidateUpstreamSessions()
                        false
                    } else {
                        selectedRoute = binding
                        true
                    }
                }
            }
            if (!restarted) {
                recordSuperseded("listener_restart")
                return
            }
            val probe = runHealthProbe(settings, timeoutMillis = 10_000)
            if (!isCurrentGeneration()) {
                relay?.invalidateUpstreamSessions()
                recordSuperseded("health_probe")
                return
            }
            val published = synchronized(underlayRecoveryStateLock) {
                if (!isCurrentGeneration()) {
                    false
                } else {
                    prefs.edit()
                        .putBoolean("ksz_mtproto_proxy_running", relay?.isRunning() == true)
                        .putBoolean("ksz_mtproto_proxy_healthy", probe.passed)
                        .putString("ksz_mtproto_proxy_state", if (probe.passed) "READY" else "DEGRADED")
                        .putString("ksz_mtproto_proxy_error", if (probe.passed) "" else probe.detail.take(160))
                        .apply()
                    true
                }
            }
            if (!published) {
                recordSuperseded("health_publish")
                return
            }
            KszEventLog.record(
                applicationContext,
                if (probe.passed) "mtproto_self_repair_completed" else "mtproto_self_repair_upstream_failed",
                if (probe.passed) "INFO" else "WARN",
                mapOf(
                    "mode" to binding.mode.name, "route" to binding.routeName,
                    "duration_ms" to probe.latencyMs.toString(), "detail" to probe.detail.take(120),
                    "recovery_generation" to recoveryGeneration.toString(),
                ),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (!isCurrentGeneration()) {
                recordSuperseded("failure")
                return
            }
            val directNetworkUnavailable =
                (mode == com.kotestrategyz.core.MtProtoRouteMode.DIRECT_ONLY ||
                    mode == com.kotestrategyz.core.MtProtoRouteMode.DIRECT_WSS) &&
                    ((failure.message ?: "").contains("DIRECT_ROUTE_UNAVAILABLE") ||
                        (failure.message ?: "").contains("DIRECT_NETWORK_UNAVAILABLE") ||
                        (failure.message ?: "").contains("DIRECT_NETWORK_NOT_VALIDATED") ||
                        (failure.message ?: "").contains("DIRECT_NETWORK_LOST"))
            val cleaned = relayRestartMutex.withLock {
                if (!isCurrentGeneration()) {
                    false
                } else if (directNetworkUnavailable && relay?.isRunning() == true) {
                    relay?.setWaitingForNetwork(true)
                    selectedRoute = null
                    prefs.edit()
                        .putBoolean("ksz_mtproto_proxy_running", true)
                        .putBoolean("ksz_mtproto_proxy_healthy", false)
                        .putString("ksz_mtproto_proxy_state", "WAITING_FOR_NETWORK")
                        .putString("ksz_mtproto_proxy_error", "Ожидаем доступную физическую сеть")
                        .apply()
                    true
                } else {
                    runCatching { relay?.close() }
                    relay = null
                    selectedRoute = null
                    true
                }
            }
            if (!cleaned) {
                recordSuperseded("failure_cleanup")
                return
            }
            val published = synchronized(underlayRecoveryStateLock) {
                if (!isCurrentGeneration()) {
                    false
                } else {
                    prefs.edit()
                        .putBoolean("ksz_mtproto_proxy_running", directNetworkUnavailable && relay?.isRunning() == true)
                        .putBoolean("ksz_mtproto_proxy_healthy", false)
                        .putString("ksz_mtproto_proxy_state", if (directNetworkUnavailable && relay?.isRunning() == true) "WAITING_FOR_NETWORK" else "ROUTE_ERROR")
                        .putString("ksz_mtproto_proxy_error", if (directNetworkUnavailable) "Ожидаем доступную физическую сеть" else failure.javaClass.simpleName)
                        .apply()
                    true
                }
            }
            if (!published) {
                recordSuperseded("failure_publish")
                return
            }
            KszEventLog.record(applicationContext, "mtproto_self_repair_failed", "ERROR", mapOf(
                "mode" to mode.name, "reason" to failure.javaClass.simpleName,
                "recovery_generation" to recoveryGeneration.toString(),
            ))
        }
    }

    private suspend fun runHealthProbe(
        settings: MtProtoProxySettings,
        timeoutMillis: Int = 25_000,
    ): MtProtoRelayProbeResult {
        // Route readiness is awaited by the background verifier, never by
        // an individual Telegram client connection.
        val binding = selectedRoute
            ?: return MtProtoRelayProbeResult(false, 0L, "MTPROTO_ROUTE_NOT_SELECTED")
        if (!binding.awaitUpstreamReady()) {
            return MtProtoRelayProbeResult(false, 0L, "${binding.routeName.uppercase()}_ROUTE_NOT_READY")
        }
        val server = relay
            ?: return MtProtoRelayProbeResult(false, 0L, "MTPROTO_RELAY_NOT_RUNNING")
        val perDcTimeout = timeoutMillis.coerceAtLeast(1_000)

        // DC2 and DC4 are independent circuits. Probe them concurrently;
        // MtProtoProxyServer coalesces duplicate work and serializes admission
        // independently for each DC, so no service-wide lock is needed here.
        val (dc2, dc4) = coroutineScope {
            listOf(
                async(Dispatchers.IO) { server.probeUpstream(2, perDcTimeout) },
                async(Dispatchers.IO) { server.probeUpstream(4, perDcTimeout) },
            ).awaitAll()
        }
        return MtProtoRelayProbeResult(
            passed = dc2.passed && dc4.passed,
            latencyMs = maxOf(dc2.latencyMs, dc4.latencyMs),
            detail = "DC2=${dc2.detail};DC4=${dc4.detail}",
        )
    }

    /**
     * Race independent TCP/443 probes bound to the exact candidate Networks.
     * The first verified connection wins; a failed/slow candidate never blocks
     * the other route beyond the shared 2.4s selection budget.
     */
    private fun raceAutoRouteCandidates(
        awgNetwork: Network,
        physical: MtProtoPhysicalNetworkRoute,
        handshakeFresh: Boolean,
    ): com.kotestrategyz.core.MtProtoUpstreamRoute? {
        if (!autoRouteProbeInFlight.compareAndSet(false, true)) {
            KszEventLog.record(applicationContext, "mtproto_auto_route_probe_skipped", "WARN", mapOf(
                "reason" to "probe_already_in_flight",
                "awg_queue_size" to awgAutoRouteProbeExecutor.queue.size.toString(),
                "direct_queue_size" to physicalAutoRouteProbeExecutor.queue.size.toString(),
            ))
            return null
        }
        val started = SystemClock.elapsedRealtime()
        var awg: java.util.concurrent.Future<Boolean>? = null
        var direct: java.util.concurrent.Future<Boolean>? = null
        var winner: com.kotestrategyz.core.MtProtoUpstreamRoute? = null
        var rejected = false
        try {
            val awgFuture = awgAutoRouteProbeExecutor.submit<Boolean> {
                probeAutoCandidate(awgNetwork) {
                    handshakeFresh && AmneziaWgController.isTunnelUp() && findAwgVpnNetwork() == awgNetwork &&
                        handshakeAge().toLongOrNull()?.let { it <= AWG_HANDSHAKE_MAX_AGE_SECONDS } == true
                }
            }
            awg = awgFuture
            val directFuture = physicalAutoRouteProbeExecutor.submit<Boolean> {
                probeAutoCandidate(physical, physical::isReady)
            }
            direct = directFuture
            val deadline = started + AUTO_ROUTE_RACE_TIMEOUT_MS
            while (SystemClock.elapsedRealtime() < deadline && winner == null) {
                if (awgFuture.isDone && runCatching { awgFuture.get() }.getOrDefault(false)) {
                    winner = com.kotestrategyz.core.MtProtoUpstreamRoute.AMNEZIAWG
                }
                if (winner == null && directFuture.isDone && runCatching { directFuture.get() }.getOrDefault(false)) {
                    winner = com.kotestrategyz.core.MtProtoUpstreamRoute.PHYSICAL_NETWORK
                }
                if (winner == null) Thread.sleep(20L)
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            rejected = true
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            if (winner != com.kotestrategyz.core.MtProtoUpstreamRoute.AMNEZIAWG) awg?.cancel(true)
            if (winner != com.kotestrategyz.core.MtProtoUpstreamRoute.PHYSICAL_NETWORK) direct?.cancel(true)
            purgeAutoRouteProbeExecutors()
            autoRouteProbeInFlight.set(false)
        }
        KszEventLog.record(applicationContext,
            "mtproto_auto_route_race_completed",
            if (winner == null || rejected) "WARN" else "INFO", mapOf(
                "winner" to (winner?.name?.lowercase() ?: "none"),
                "awg_probe" to if (awg?.isDone == true && awg?.isCancelled == false) runCatching { awg?.get().toString() }.getOrDefault("error") else "pending_or_cancelled",
                "direct_probe" to if (direct?.isDone == true && direct?.isCancelled == false) runCatching { direct?.get().toString() }.getOrDefault("error") else "pending_or_cancelled",
                "duration_ms" to (SystemClock.elapsedRealtime() - started).toString(),
                "timeout_ms" to AUTO_ROUTE_RACE_TIMEOUT_MS.toString(),
                "executor_rejected" to rejected.toString(),
                "awg_queue_size" to awgAutoRouteProbeExecutor.queue.size.toString(),
                "direct_queue_size" to physicalAutoRouteProbeExecutor.queue.size.toString(),
            ))
        return winner
    }

    /**
     * Run even single-candidate DNS checks off the watchdog thread. A resolver
     * timeout is an inconclusive probe, not proof that the current route is lost.
     */
    private fun runAutoRouteProbe(
        route: com.kotestrategyz.core.MtProtoUpstreamRoute,
        probe: () -> Boolean,
    ): Boolean? {
        if (!autoRouteProbeInFlight.compareAndSet(false, true)) {
            KszEventLog.record(applicationContext, "mtproto_auto_route_probe_skipped", "WARN", mapOf(
                "reason" to "probe_already_in_flight",
                "awg_queue_size" to awgAutoRouteProbeExecutor.queue.size.toString(),
                "direct_queue_size" to physicalAutoRouteProbeExecutor.queue.size.toString(),
            ))
            return null
        }
        val executor = autoRouteProbeExecutor(route)
        var future: java.util.concurrent.Future<Boolean>? = null
        try {
            val submitted = executor.submit<Boolean> { probe() }
            future = submitted
            return submitted.get(AUTO_ROUTE_RACE_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (_: java.util.concurrent.TimeoutException) {
            return null
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            KszEventLog.record(applicationContext, "mtproto_auto_route_probe_skipped", "WARN", mapOf(
                "reason" to "bounded_executor_saturated",
                "route" to route.name.lowercase(),
                "awg_queue_size" to awgAutoRouteProbeExecutor.queue.size.toString(),
                "direct_queue_size" to physicalAutoRouteProbeExecutor.queue.size.toString(),
            ))
            return null
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return null
        } catch (_: Exception) {
            return false
        } finally {
            future?.cancel(true)
            purgeAutoRouteProbeExecutors()
            autoRouteProbeInFlight.set(false)
        }
    }

    private fun probeAutoCandidate(
        network: Network,
        stillValid: () -> Boolean,
    ): Boolean = runCatching {
        if (!stillValid()) return@runCatching false
        // AWG source verification is intentionally IPv4-only. Do not let an
        // IPv6-first DNS answer hide a reachable IPv4 endpoint.
        val addresses = network.getAllByName(AWG_DNS_READINESS_HOST)
            .filterIsInstance<java.net.Inet4Address>()
        val deadline = SystemClock.elapsedRealtime() + AUTO_ROUTE_RACE_TIMEOUT_MS
        for (address in addresses) {
            if (!stillValid()) return@runCatching false
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0L) break
            val timeout = minOf(AUTO_ROUTE_PROBE_CONNECT_TIMEOUT_MS.toLong(), remaining)
                .toInt().coerceAtLeast(1)
            val passed = runCatching {
                java.net.Socket().use { socket ->
                    network.bindSocket(socket)
                    socket.connect(java.net.InetSocketAddress(address, AUTO_ROUTE_PROBE_PORT), timeout)
                    verifyAwgSocketSource(socket) && stillValid()
                }
            }.getOrDefault(false)
            if (passed) return@runCatching true
        }
        false
    }.getOrDefault(false)

    private fun probeAutoCandidate(
        physical: MtProtoPhysicalNetworkRoute,
        stillValid: () -> Boolean,
    ): Boolean = runCatching {
        if (!stillValid()) return@runCatching false
        val ipv6Supported = physical.supportsIpv6()
        // Prefer IPv4, but try IPv6 too when this exact Network has a global
        // address and default route. Never let a single bad DNS answer veto AUTO.
        val addresses = physical.resolveHost(AWG_DNS_READINESS_HOST)
            .filter { it is java.net.Inet4Address || (ipv6Supported && com.kotestrategyz.core.MtProtoIpv6AddressPolicy.isGlobalUnicast(it)) }
            .sortedBy { if (it is java.net.Inet4Address) 0 else 1 }
        val deadline = SystemClock.elapsedRealtime() + AUTO_ROUTE_RACE_TIMEOUT_MS
        for (address in addresses) {
            if (!stillValid()) return@runCatching false
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0L) break
            val timeout = minOf(AUTO_ROUTE_PROBE_CONNECT_TIMEOUT_MS.toLong(), remaining)
                .toInt().coerceAtLeast(1)
            val passed = runCatching {
                java.net.Socket().use { socket ->
                    if (!physical.bindSocket(socket)) return@use false
                    socket.connect(java.net.InetSocketAddress(address, AUTO_ROUTE_PROBE_PORT), timeout)
                    physical.verifySocketSource(socket) && stillValid()
                }
            }.getOrDefault(false)
            if (passed) return@runCatching true
        }
        false
    }.getOrDefault(false)

    /** Wait for both the AWG Network and a fresh peer handshake; callers may bound the wait. */
    private fun awaitAwgReadyForCandidateProbe(timeoutMillis: Long = 12_000L): Boolean {
        // DNS is not a readiness/admission gate. A fresh peer handshake and
        // the uniquely identified TUN allow a real upstream attempt; DNS is
        // consulted only by resolveAwgHost when the last-good cache misses.
        val tunnelUp = AmneziaWgController.isTunnelUp()
        val network = if (tunnelUp) findAwgVpnNetwork() else null
        val age = handshakeAge().toLongOrNull()
        val handshakeFresh = age != null && age <= AWG_HANDSHAKE_MAX_AGE_SECONDS
        val ready = tunnelUp && network != null && handshakeFresh &&
            AmneziaWgController.isTunnelUp() && findAwgVpnNetwork() == network
        if (ready) {
            KszEventLog.record(applicationContext, "mtproto_awg_route_identity_ready", details = mapOf(
                "handshake_age_s" to age.toString(),
                "dns_probe" to "deferred_until_cache_miss",
                "data_plane_probe" to "not_run",
            ))
        } else if (timeoutMillis >= 1_000L) {
            val reason = when {
                !tunnelUp -> "awg_tunnel_not_up"
                network == null -> "awg_vpn_network_not_ready"
                !handshakeFresh -> "awg_handshake_not_fresh"
                else -> "awg_network_changed"
            }
            KszEventLog.record(applicationContext, "mtproto_awg_upstream_not_ready", "WARN", mapOf(
                "reason" to reason, "stage" to "route_identity_gate",
                "handshake_age_s" to handshakeAge(),
            ))
        }
        return ready
    }

    /** Select only the uniquely identifiable KSZ VPN Network; ambiguity fails closed. */
    private fun findAwgVpnNetwork(): Network? {
        val manager = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        @Suppress("DEPRECATION")
        val vpnNetworks = manager.allNetworks.mapNotNull { network ->
            val caps = manager.getNetworkCapabilities(network) ?: return@mapNotNull null
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) network to caps else null
        }
        val exactMatches = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            vpnNetworks.filter { (_, caps) -> vpnSessionId(caps) == "kszawg" }
        } else emptyList()
        return when {
            exactMatches.size == 1 -> exactMatches.single().first
            exactMatches.size > 1 -> null
            vpnNetworks.size == 1 && AmneziaWgController.isTunnelUp() -> vpnNetworks.single().first
            else -> null
        }
    }

    private fun hasUsableAwgNetwork(): Boolean =
        AmneziaWgController.isTunnelUp() && findAwgVpnNetwork() != null

    private fun onUnderlayNetworkChanged(
        event: String,
        network: Network,
        knownDetails: Pair<String, Boolean>? = null,
    ) {
        val requestedMode = readRouteMode(PreferenceManager.getDefaultSharedPreferences(applicationContext))
        if (requestedMode == com.kotestrategyz.core.MtProtoRouteMode.AWG_ONLY) {
            scope.launch(Dispatchers.IO) {
                KszEventLog.record(this@AmneziaMtProtoRelayService, "mtproto_underlay_change_ignored", "INFO", mapOf(
                    "event" to event,
                    "network" to network.toString(),
                    "kind" to (knownDetails?.first ?: "unknown"),
                    "mode" to requestedMode.name,
                    "reason" to "awg_tunnel_independent_of_physical_underlay",
                ))
            }
            return
        }
        // In DIRECT mode, only events for the exact bound Network may supersede
        // recovery; an additional validated Wi-Fi/cellular candidate is not a handover.
        val currentBinding = selectedRoute
        val directMode = requestedMode == com.kotestrategyz.core.MtProtoRouteMode.DIRECT_ONLY ||
            requestedMode == com.kotestrategyz.core.MtProtoRouteMode.DIRECT_WSS
        val stickyPhysicalMode = directMode || requestedMode == com.kotestrategyz.core.MtProtoRouteMode.AUTO
        if (stickyPhysicalMode && currentBinding?.route == com.kotestrategyz.core.MtProtoUpstreamRoute.PHYSICAL_NETWORK) {
            val boundHandle = currentBinding.routeIdentity.substringAfter("physical:").toLongOrNull()
            val eventHandle = network.networkHandle
            if (boundHandle != eventHandle) {
                KszEventLog.record(applicationContext, "mtproto_underlay_change_ignored", "INFO", mapOf(
                    "event" to event,
                    "network_handle" to eventHandle.toString(),
                    "bound_network_handle" to (boundHandle?.toString() ?: "unknown"),
                    "reason" to "sticky_physical_network_binding",
                ))
                return
            }
            if (event in setOf("available", "capabilities", "capabilities_changed") && knownDetails?.second == true) {
                KszEventLog.record(applicationContext, "mtproto_underlay_change_ignored", "INFO", mapOf(
                    "event" to event,
                    "network_handle" to eventHandle.toString(),
                    "reason" to "bound_network_remains_validated",
                ))
                return
            }
            if (event == "lost" || event == "capabilities_lost" ||
                (event == "capabilities_changed" && knownDetails?.second == false)
            ) {
                if (!pendingUnderlayInvalidationHandles.add(eventHandle)) {
                    KszEventLog.record(applicationContext, "mtproto_underlay_invalidation_debounced", "INFO", mapOf(
                        "event" to event,
                        "network_handle" to eventHandle.toString(),
                        "window_ms" to "3000",
                    ))
                    return
                }
                scope.launch(Dispatchers.IO) {
                    try {
                        delay(3_000L)
                        val manager = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager
                        val currentCaps = manager?.getNetworkCapabilities(network)
                        val stillValid = currentCaps != null &&
                            isPhysicalUnderlay(currentCaps) &&
                            currentCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                        if (stillValid) {
                            KszEventLog.record(applicationContext, "mtproto_direct_network_invalidity_cleared", details = mapOf(
                                "network_handle" to eventHandle.toString(),
                                "window_ms" to "3000",
                            ))
                        } else {
                            val latest = selectedRoute
                            val latestHandle = latest?.routeIdentity?.substringAfter("physical:")?.toLongOrNull()
                            val routeMovedAway = latest?.route == com.kotestrategyz.core.MtProtoUpstreamRoute.AMNEZIAWG ||
                                (latest?.route == com.kotestrategyz.core.MtProtoUpstreamRoute.PHYSICAL_NETWORK &&
                                    latestHandle != eventHandle)
                            if (routeMovedAway) {
                                KszEventLog.record(applicationContext, "mtproto_underlay_invalidation_superseded", "INFO", mapOf(
                                    "network_handle" to eventHandle.toString(),
                                    "current_route" to (latest?.routeName ?: "none"),
                                ))
                            } else {
                                onUnderlayNetworkChanged("invalidated", network, knownDetails)
                            }
                        }
                    } finally {
                        pendingUnderlayInvalidationHandles.remove(eventHandle)
                    }
                }
                return
            }
        }
        val generation = underlayChangeGeneration.incrementAndGet()
        scope.launch(Dispatchers.IO) {
            try {
                underlayEventMutex.withLock {
                    if (underlayChangeGeneration.get() != generation) return@withLock
                    processUnderlayNetworkChanged(event, network, knownDetails, generation)
                }
            } catch (failure: Throwable) {
                if (failure is CancellationException || failure is VirtualMachineError || failure is ThreadDeath) throw failure
                KszEventLog.record(applicationContext, "mtproto_underlay_processing_failed", "ERROR", mapOf(
                    "component" to event,
                    "error_type" to failure.javaClass.simpleName,
                ))
            }
        }
    }

    private fun processUnderlayNetworkChanged(
        event: String,
        network: Network,
        knownDetails: Pair<String, Boolean>?,
        recoveryGeneration: Long,
    ) {

        val id = network.toString()
        val connectivity = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager
        val capabilities = connectivity?.getNetworkCapabilities(network)
        val details = knownDetails ?: capabilities?.let(::underlayDetails) ?: ("unknown" to false)
        val recoveryPrefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
        val requestedMode = readRouteMode(recoveryPrefs)
        if (requestedMode == com.kotestrategyz.core.MtProtoRouteMode.AWG_ONLY) {
            // AWG owns the logical tunnel route; changing its physical underlay
            // must not tear down the MTProto listener or its upstream sessions.
            KszEventLog.record(this, "mtproto_underlay_change_ignored", "INFO", mapOf(
                "event" to event,
                "network" to id,
                "kind" to details.first,
                "mode" to requestedMode.name,
                "reason" to "awg_tunnel_independent_of_physical_underlay",
            ))
            return
        }
        synchronized(underlayRecoveryStateLock) {
            if (underlayChangeGeneration.get() != recoveryGeneration) return
            // A handover invalidates the previous selection signature even if
            // Android later reuses the same Network handle and capabilities.
            lastDirectNetworkSelectionSignature.set(null)
            // Network callbacks can arrive while the foreground service is still
            // starting. Do not overwrite STARTING with RECOVERING before a relay exists.
            if (relay != null) {
                recoveryPrefs.edit()
                    .putBoolean("ksz_mtproto_proxy_healthy", false)
                    .putString("ksz_mtproto_proxy_state", "RECOVERING")
                    .putString("ksz_mtproto_proxy_error", "Смена сети: ожидаем стабилизации маршрута")
                    .apply()
            }
        }

        recoveryPrefs.edit()
            .putString("ksz_mtproto_last_transition_reason", when (event) {
                "available" -> "Обнаружена новая сеть; проверяется доступность маршрута."
                "lost" -> "Текущая сеть потеряна; требуется выбрать доступный маршрут."
                else -> "Изменились параметры сети; маршрут будет перепроверен."
            })
            .apply()
        KszEventLog.record(this, "mtproto_underlay_network_changed", "WARN", mapOf(
            "event" to event, "network" to id, "kind" to details.first,
            "validated" to details.second.toString(),
            "recovery_generation" to recoveryGeneration.toString(),
        ))
        // Existing Telegram sessions were established on the previous underlay.
        // Close them before resetting route state so they cannot keep using stale
        // upstream sockets while the listener is being rebound to the new network.
        val invalidatedSessions = relay?.invalidateUpstreamSessions() ?: 0
        KszEventLog.record(this, "mtproto_handover_sessions_invalidated", details = mapOf(
            "sessions" to invalidatedSessions.toString(),
        ))
        // The relay generation is now advanced and in-flight connects are fenced;
        // clear the persisted WSS cache only after that fence is in place.
        MtProtoLastGoodRouteStore.clearAll(applicationContext)
        KszEventLog.record(this, "mtproto_last_good_routes_invalidated", "INFO", mapOf(
            "reason" to "underlay_network_changed",
            "event" to event,
            "network_kind" to details.first,
        ))
        relay?.resetUpstreamCircuitBreaker("underlay_network_changed")
        scope.launch {
            delay(1_500)
            relayRestartMutex.withLock {
                // Debounce rapid Wi-Fi/cellular flaps. A delayed task from an older
                // callback must never win over the newest underlay snapshot.
                if (underlayChangeGeneration.get() != recoveryGeneration) {
                    KszEventLog.record(applicationContext, "mtproto_handover_recovery_superseded", details = mapOf(
                        "generation" to recoveryGeneration.toString(),
                        "current_generation" to underlayChangeGeneration.get().toString(),
                    ))
                    return@withLock
                }
                val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
                // A failed/superseded route replacement may have closed and cleared
                // the relay. Permit the next underlay callback to recover from
                // ROUTE_ERROR/RECOVERING; only skip callbacks during initial startup.
                if (relay == null && prefs.getString("ksz_mtproto_proxy_state", "STOPPED") == "STARTING") {
                    return@withLock
                }
                prefs.edit().putBoolean("ksz_mtproto_proxy_healthy", false)
                    .putString("ksz_mtproto_proxy_state", "RECOVERING")
                    .putString("ksz_mtproto_proxy_error", "Смена сети: перепроверяем выбранный маршрут")
                    .apply()
                runCatching {
                    // A previous recovery may have failed closed and cleared selectedRoute.
                    // A later physical-network event must still be able to establish a fresh route.
                    val previousRouteName = selectedRoute?.routeName ?: "none"
                    // Re-select the route after handover. AUTO may move AWG <-> physical;
                    // DIRECT_ONLY never selects AWG, and AWG_ONLY never selects physical.
                    val next = buildSelectedRouteBinding(prefs)
                    if (underlayChangeGeneration.get() != recoveryGeneration) {
                        KszEventLog.record(applicationContext, "mtproto_handover_recovery_superseded", details = mapOf(
                            "generation" to recoveryGeneration.toString(),
                            "current_generation" to underlayChangeGeneration.get().toString(),
                            "stage" to "route_selection",
                        ))
                        return@runCatching
                    }
                    val secret = loadRelaySecret(prefs)
                    val settings = MtProtoProxySettings(secretHex = secret)
                    restartListener(settings, "UNDERLAY_NETWORK_CHANGED", next)
                    activeSettings = settings
                    if (underlayChangeGeneration.get() != recoveryGeneration) {
                        // A newer callback may have invalidated the previous relay
                        // just before this stale restart completed.
                        // Fence that replacement too; the newest recovery will replace it.
                        relay?.invalidateUpstreamSessions()
                        KszEventLog.record(applicationContext, "mtproto_handover_recovery_superseded", details = mapOf(
                            "generation" to recoveryGeneration.toString(),
                            "current_generation" to underlayChangeGeneration.get().toString(),
                            "stage" to "listener_restart",
                        ))
                        return@runCatching
                    }
                    selectedRoute = next
                    KszEventLog.record(applicationContext, "mtproto_route_reselected_after_handover", details = mapOf(
                        "mode" to next.mode.name,
                        "previous_route" to previousRouteName,
                        "route" to next.routeName,
                    ))
                    var probe = MtProtoRelayProbeResult(false, 0L, "MTPROTO_NO_VERIFIED_ROUTE_AVAILABLE")
                    if (next.route != com.kotestrategyz.core.MtProtoUpstreamRoute.UNAVAILABLE) {
                        for (attempt in 1..3) {
                            probe = runHealthProbe(settings, timeoutMillis = 8_000)
                            if (probe.passed) break
                            if (attempt < 3) delay(attempt * 1_000L)
                        }
                    }
                    if (underlayChangeGeneration.get() != recoveryGeneration) {
                        KszEventLog.record(applicationContext, "mtproto_handover_recovery_superseded", details = mapOf(
                            "generation" to recoveryGeneration.toString(),
                            "current_generation" to underlayChangeGeneration.get().toString(),
                            "stage" to "health_probe",
                        ))
                        return@runCatching
                    }
                    val healthPublished = synchronized(underlayRecoveryStateLock) {
                        if (underlayChangeGeneration.get() != recoveryGeneration) {
                            false
                        } else {
                            prefs.edit()
                                .putBoolean("ksz_mtproto_proxy_healthy", probe.passed)
                                .putString(
                                    "ksz_mtproto_proxy_state",
                                    if (next.route == com.kotestrategyz.core.MtProtoUpstreamRoute.UNAVAILABLE) "WAITING_FOR_NETWORK"
                                    else if (probe.passed) "READY" else "DEGRADED",
                                )
                                .putString(
                                    "ksz_mtproto_proxy_error",
                                    if (next.route == com.kotestrategyz.core.MtProtoUpstreamRoute.UNAVAILABLE) "Ожидаем проверенный маршрут до Telegram"
                                    else if (probe.passed) "" else probe.detail.take(160),
                                )
                                .apply()
                            true
                        }
                    }
                    if (!healthPublished) {
                        KszEventLog.record(applicationContext, "mtproto_handover_recovery_superseded", details = mapOf(
                            "generation" to recoveryGeneration.toString(),
                            "current_generation" to underlayChangeGeneration.get().toString(),
                            "stage" to "health_publish",
                        ))
                        return@runCatching
                    }
                    if (!probe.passed && next.route != com.kotestrategyz.core.MtProtoUpstreamRoute.UNAVAILABLE) {
                        KszEventLog.record(applicationContext, "mtproto_network_recovery_probe_exhausted", "WARN",
                            mapOf("route" to next.routeName, "detail" to probe.detail.take(100)))
                    } else if (next.route == com.kotestrategyz.core.MtProtoUpstreamRoute.UNAVAILABLE) {
                        KszEventLog.record(applicationContext, "mtproto_network_recovery_waiting_for_verified_route", "WARN",
                            mapOf("listener_kept" to "true"))
                    }
                }.onFailure { error ->
                    if (error is CancellationException) throw error
                    if (underlayChangeGeneration.get() != recoveryGeneration) {
                        KszEventLog.record(applicationContext, "mtproto_handover_recovery_superseded", details = mapOf(
                            "generation" to recoveryGeneration.toString(),
                            "current_generation" to underlayChangeGeneration.get().toString(),
                            "stage" to "recovery_error",
                        ))
                        return@onFailure
                    }
                    // A missing/invalid physical route is a recoverable waiting state,
                    // not a reason to tear down the loopback listener. Clients are held
                    // for at most three seconds by the listener's admission gate.
                    val directNetworkUnavailable =
                        (requestedMode == com.kotestrategyz.core.MtProtoRouteMode.DIRECT_ONLY ||
                            requestedMode == com.kotestrategyz.core.MtProtoRouteMode.DIRECT_WSS) &&
                            ((error.message ?: "").contains("DIRECT_ROUTE_UNAVAILABLE") ||
                                (error.message ?: "").contains("DIRECT_NETWORK_UNAVAILABLE") ||
                                (error.message ?: "").contains("DIRECT_NETWORK_NOT_VALIDATED") ||
                                (error.message ?: "").contains("DIRECT_NETWORK_LOST"))
                    val failurePublished = synchronized(underlayRecoveryStateLock) {
                        if (underlayChangeGeneration.get() != recoveryGeneration) {
                            false
                        } else if (directNetworkUnavailable && relay?.isRunning() == true) {
                            relay?.setWaitingForNetwork(true)
                            selectedRoute = null
                            prefs.edit()
                                .putBoolean("ksz_mtproto_proxy_running", true)
                                .putBoolean("ksz_mtproto_proxy_healthy", false)
                                .putString("ksz_mtproto_proxy_state", "WAITING_FOR_NETWORK")
                                .putString("ksz_mtproto_proxy_error", "Ожидаем доступную физическую сеть")
                                .putString(
                                    "ksz_mtproto_last_transition_reason",
                                    "Физическая сеть недоступна; локальный слушатель сохранён, ожидаем восстановления.",
                                )
                                .apply()
                            true
                        } else {
                            runCatching { relay?.close() }
                            relay = null
                            selectedRoute = null
                            prefs.edit()
                                .putBoolean("ksz_mtproto_proxy_running", false)
                                .putBoolean("ksz_mtproto_proxy_healthy", false)
                                .putString("ksz_mtproto_proxy_state", "ROUTE_ERROR")
                                .putString("ksz_mtproto_proxy_error", "UNDERLAY_ROUTE_RESELECT_FAILED")
                                .apply()
                            true
                        }
                    }
                    if (!failurePublished) {
                        KszEventLog.record(applicationContext, "mtproto_handover_recovery_superseded", details = mapOf(
                            "generation" to recoveryGeneration.toString(),
                            "current_generation" to underlayChangeGeneration.get().toString(),
                            "stage" to "failure_publish",
                        ))
                        return@onFailure
                    }
                    KszEventLog.record(applicationContext, "mtproto_network_recovery_failed", "ERROR",
                        mapOf("reason" to (error.message ?: error.javaClass.simpleName).take(120)))
                }
            }
        }
    }

    /**
     * Reconfigure intents can be delivered more than once while startup is active
     * (AWG connect plus network callbacks). Do not recycle a healthy listener when
     * the selected route identity, transport policy and Telegram secret are unchanged.
     */
    private fun isSameRouteBinding(
        current: SelectedRouteBinding?,
        requested: SelectedRouteBinding,
    ): Boolean {
        if (current == null) return false
        return current.mode == requested.mode &&
            current.route == requested.route &&
            current.routeName == requested.routeName &&
            current.routeIdentity == requested.routeIdentity &&
            current.allowDirectTcpFallback == requested.allowDirectTcpFallback &&
            current.allowIpv6DirectRoute == requested.allowIpv6DirectRoute
    }

    @Synchronized
    private fun restartListener(
        settings: MtProtoProxySettings,
        reason: String,
        binding: SelectedRouteBinding = selectedRoute ?: throw java.io.IOException("MTPROTO_ROUTE_NOT_SELECTED"),
    ) {
        // A listener replacement is an explicit route-generation boundary:
        // cached TCP failures from the previous route must not suppress probes.
        MtProtoWsFailureCache.clearAll()
        KszEventLog.record(applicationContext, "mtproto_ws_negative_cache_cleared", details = mapOf(
            "reason" to reason.take(64),
        ))
        runCatching { relay?.close() }
        val replacement = MtProtoProxyServer(
            settings = settings,
            prepareSocket = binding.prepareSocket,
            verifyConnected = binding.verifyConnected,
            resolveHost = binding.resolveHost,
            connectTimeoutMillis = 6_000,
            eventContext = applicationContext,
            mtProxyEndpoint = MtProxyEndpointStore(
                PreferenceManager.getDefaultSharedPreferences(applicationContext)
            ).load(),
            awaitUpstreamReady = binding.awaitUpstreamReady,
            allowDirectTcpFallback = binding.allowDirectTcpFallback,
            routeLabel = binding.routeName,
            allowIpv6DirectRoute = binding.allowIpv6DirectRoute,
            cacheNetworkHandle = binding.networkHandle,
        )
        replacement.start()
        replacement.setWaitingForNetwork(
            binding.route == com.kotestrategyz.core.MtProtoUpstreamRoute.UNAVAILABLE
        )
        relay = replacement
        KszEventLog.record(applicationContext, "mtproto_relay_restarted", "WARN", mapOf(
            "reason" to reason, "mode" to binding.mode.name, "route" to binding.routeName,
        ))
    }

    /** Seconds since last AWG handshake, "never" if none completed, or "unavailable". */
    private fun handshakeAge(): String {
        val handshake = AmneziaWgController.lastHandshakeEpochSeconds()
        return when {
            handshake > 0 -> (System.currentTimeMillis() / 1000 - handshake).coerceAtLeast(0).toString()
            handshake == 0L -> "never"
            else -> "unavailable"
        }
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
            .setContentText("MTProto · выбранный маршрут")
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val AWG_HANDSHAKE_MAX_AGE_SECONDS = 180L
        private const val AWG_DNS_READINESS_HOST = "kws2.web.telegram.org"
        private const val AUTO_ROUTE_RACE_TIMEOUT_MS = 2_400L
        private const val AUTO_ROUTE_PROBE_CONNECT_TIMEOUT_MS = 1_700
        private const val PRE_BIND_RETRY_ATTEMPTS = 3
        private const val PRE_BIND_RETRY_DELAY_MS = 500L
        private const val PRE_BIND_READINESS_WINDOW_MS = 500L
        private const val AUTO_ROUTE_PROBE_PORT = 443
        const val ACTION_START = "com.kotestrategyz.mobile.action.START_AWG_MTPROTO_RELAY"
        private const val CHANNEL_ID = "ksz-awg-mtproto"
        private const val NOTIFICATION_ID = 51443

        const val ACTION_RECONFIGURE_MTPROTO = "com.kotestrategyz.mobile.action.RECONFIGURE_MTPROTO"
        const val ACTION_STOP_MTPROTO = "com.kotestrategyz.mobile.action.STOP_MTPROTO"
        const val ACTION_RECOVER = "com.kotestrategyz.mobile.action.RECOVER_MTPROTO"

        fun recover(context: android.content.Context) {
            if (appStatus.first == AppStatus.Running && appStatus.second == Mode.VPN) {
                context.startService(Intent(context, ByeDpiVpnService::class.java).setAction(ACTION_RECONFIGURE_MTPROTO))
                return
            }
            val intent = Intent(context, AmneziaMtProtoRelayService::class.java).setAction(ACTION_RECOVER)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun start(context: android.content.Context) {
            // ByeDPI's VpnService already owns the foreground notification and
            // embeds the direct MTProto relay. Reconfigure that single listener
            // instead of starting a second service on the same loopback port.
            if (appStatus.first == AppStatus.Running && appStatus.second == Mode.VPN) {
                KszEventLog.record(context, "mtproto_route_delegated_to_byedpi", details = mapOf("mode" to (
                    PreferenceManager.getDefaultSharedPreferences(context).getString("ksz_mtproto_route_mode", com.kotestrategyz.core.MtProtoRouteMode.DEFAULT.name) ?: com.kotestrategyz.core.MtProtoRouteMode.DEFAULT.name
                )))
                context.startService(Intent(context, ByeDpiVpnService::class.java).setAction(ACTION_RECONFIGURE_MTPROTO))
                return
            }
            val intent = Intent(context, AmneziaMtProtoRelayService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun reconfigure(context: android.content.Context) {
            if (appStatus.first == AppStatus.Running && appStatus.second == Mode.VPN) {
                context.startService(Intent(context, ByeDpiVpnService::class.java).setAction(ACTION_RECONFIGURE_MTPROTO))
                return
            }
            val intent = Intent(context, AmneziaMtProtoRelayService::class.java)
                .setAction(ACTION_RECONFIGURE_MTPROTO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun stop(context: android.content.Context) {
            if (appStatus.first == AppStatus.Running && appStatus.second == Mode.VPN) {
                context.startService(Intent(context, ByeDpiVpnService::class.java).setAction(ACTION_STOP_MTPROTO))
                return
            }
            context.stopService(Intent(context, AmneziaMtProtoRelayService::class.java))
        }

        suspend fun stopStandaloneAndAwait(context: android.content.Context) {
            val stopped = context.stopService(Intent(context, AmneziaMtProtoRelayService::class.java))
            if (!stopped) return
            val prefs = PreferenceManager.getDefaultSharedPreferences(context)
            delay(100L)
            val stoppedCleanly = withTimeoutOrNull(5_000L) {
                while (prefs.getBoolean("ksz_mtproto_proxy_running", false) ||
                    prefs.getString("ksz_mtproto_proxy_state", "STOPPED") != "STOPPED"
                ) delay(50L)
                true
            } ?: false
            check(stoppedCleanly) { "MTPROTO_RELAY_STOP_TIMEOUT" }
        }
    }
}
