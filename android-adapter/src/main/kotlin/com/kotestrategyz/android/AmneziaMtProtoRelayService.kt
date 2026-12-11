package com.kotestrategyz.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.preference.PreferenceManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps the local MTProto relay alive while AmneziaWG owns Android's VPN slot.
 * Upstream sockets are deliberately NOT protected: Android routes them through
 * the active AWG TUN according to that profile's AllowedIPs.
 */
class AmneziaMtProtoRelayService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var relay: MtProtoProxyServer? = null
    private data class UnderlaySnapshot(
        val kind: String,
        val validated: Boolean,
        val fingerprint: String,
    )
    private val physicalNetworkDetails = java.util.concurrent.ConcurrentHashMap<String, UnderlaySnapshot>()
    private val awgVpnNetworkDetails = java.util.concurrent.ConcurrentHashMap<String, UnderlaySnapshot>()
    private val awgRouteChangePending = AtomicBoolean(false)
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val relayRestartMutex = Mutex()
    // One startup/watchdog coroutine owns the relay for this Service instance.
    @Volatile private var startupJob: Job? = null
    @Volatile private var latestStartId: Int = 0
    private val healthProbeMutex = Mutex()
    @Volatile private var lastUnderlayRecoveryAt = 0L
    @Volatile private var lastAwgRouteRecoveryAtMs = 0L
    @Volatile private var awgRouteReadyAtMs = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        startForeground(NOTIFICATION_ID, notification())
        val connectivity = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (connectivity != null) {
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val caps = connectivity.getNetworkCapabilities(network) ?: return
                    when {
                        isPhysicalUnderlay(caps) ->
                            updateUnderlay("available", network, caps, connectivity)
                        isSelectedAwgVpn(network, caps, connectivity) ->
                            updateAwgVpnNetwork("available", network, caps, connectivity)
                    }
                }
                override fun onLost(network: Network) {
                    removeUnderlay("lost", network)
                    removeAwgVpnNetwork("lost", network)
                }
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    when {
                        isPhysicalUnderlay(caps) ->
                            updateUnderlay("capabilities", network, caps, connectivity)
                        isSelectedAwgVpn(network, caps, connectivity) ->
                            updateAwgVpnNetwork("capabilities", network, caps, connectivity)
                        else -> {
                            removeUnderlay("capabilities_lost", network)
                            removeAwgVpnNetwork("capabilities_lost", network)
                        }
                    }
                }
                override fun onLinkPropertiesChanged(
                    network: Network,
                    linkProperties: android.net.LinkProperties,
                ) {
                    val caps = connectivity.getNetworkCapabilities(network) ?: return
                    when {
                        isPhysicalUnderlay(caps) ->
                            updateUnderlay("link_properties", network, caps, connectivity)
                        isSelectedAwgVpn(network, caps, connectivity) ->
                            updateAwgVpnNetwork("link_properties", network, caps, connectivity)
                    }
                }
            }
            // Seed existing physical networks before callback registration.
            // Android may replay onAvailable for networks that are already present.
            @Suppress("DEPRECATION")
            connectivity.allNetworks.forEach { network ->
                val caps = connectivity.getNetworkCapabilities(network)
                if (caps != null) {
                    when {
                        isPhysicalUnderlay(caps) ->
                            physicalNetworkDetails[network.toString()] =
                                underlayDetails(caps, connectivity.getLinkProperties(network))
                        isSelectedAwgVpn(network, caps, connectivity) ->
                            awgVpnNetworkDetails[network.toString()] =
                                awgVpnDetails(caps, connectivity.getLinkProperties(network))
                    }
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

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        if (startupJob?.isActive == true) {
            KszEventLog.record(this, "mtproto_awg_relay_start_ignored", "INFO", mapOf("reason" to "already_starting_or_running"))
            return START_NOT_STICKY
        }
        startupJob = scope.launch {
            if (!AmneziaWgController.isRunning()) {
                KszEventLog.record(this@AmneziaMtProtoRelayService, "mtproto_awg_relay_rejected", "WARN", mapOf("reason" to "AWG_NOT_RUNNING"))
                stopSelfResult(latestStartId)
                return@launch
            }
            awgRouteReadyAtMs = SystemClock.elapsedRealtime()
            runCatching {
                val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
                val secret = MtProtoSecretStore(prefs).loadOrCreate()
                val settings = MtProtoProxySettings(secretHex = secret)
                val mtProxyEndpoint = MtProxyEndpointStore(prefs).load()
                val server = MtProtoProxyServer(
                    settings = settings,
                    // Returning true permits the socket without VpnService.protect().
                    // This is intentional: the normal app route must enter the AWG TUN.
                    prepareSocket = { socket -> prepareAwgSocket(socket) },
                    verifyConnected = { socket -> verifyAwgSocketSource(socket) },
                    // Resolve WebSocket hosts through the selected AWG Network itself.
                    // Default-process DNS can otherwise use the physical underlay before
                    // the later TCP socket is bound to the VPN, causing false DNS failures.
                    resolveHost = { host -> resolveAwgHost(host) },
                    connectTimeoutMillis = 6_000,
                    eventContext = applicationContext,
                    mtProxyEndpoint = mtProxyEndpoint,
                    awaitUpstreamReady = { awaitAwgReadyForCandidateProbe() },
                )
                server.start()
                server.resetUpstreamCircuitBreaker("awg_connected")
                KszEventLog.record(applicationContext, "mtproto_awg_connected")
                prefs.edit()
                    .putBoolean("ksz_mtproto_proxy_running", true)
                    .putBoolean("ksz_mtproto_proxy_healthy", false)
                    .putString("ksz_mtproto_proxy_state", "STARTING")
                    .putString("ksz_mtproto_proxy_error", "")
                    .putInt("ksz_mtproto_proxy_clients", 0)
                    .apply()
                relay = server
                KszEventLog.record(applicationContext, "mtproto_awg_relay_started", details = mapOf("port" to settings.port.toString(), "routing" to "android_vpn_awg"))
                val probe = runHealthProbe(settings)
                prefs.edit()
                    .putBoolean("ksz_mtproto_proxy_healthy", probe.passed)
                    .putString("ksz_mtproto_proxy_state", if (probe.passed) "READY" else "DEGRADED")
                    .putString("ksz_mtproto_proxy_error", if (probe.passed) "" else probe.detail.take(160))
                    .apply()
                KszEventLog.record(
                    applicationContext,
                    if (probe.passed) "mtproto_awg_relay_verified" else "mtproto_awg_relay_probe_failed",
                    if (probe.passed) "INFO" else "WARN",
                    mapOf(
                        "duration_ms" to probe.latencyMs.toString(),
                        "detail" to probe.detail.take(100),
                        "handshake_age_s" to handshakeAge(),
                    ),
                )
                var awgWasReady = probe.passed && hasUsableAwgNetwork()
                var lastProbeAt = SystemClock.elapsedRealtime()
                while (isActive) {
                    val routeChanged = awgRouteChangePending.getAndSet(false)
                    val awgReady = AmneziaWgController.isRunning() && hasUsableAwgNetwork()
                    if (routeChanged) {
                        relayRestartMutex.withLock {
                            if (awgWasReady) {
                                relay?.resetUpstreamCircuitBreaker("awg_vpn_network_changed")
                                val invalidated = relay?.invalidateUpstreamSessions() ?: 0
                                KszEventLog.record(applicationContext, "mtproto_awg_sessions_invalidated",
                                    details = mapOf("reason" to "awg_vpn_network_changed", "sessions" to invalidated.toString()))
                            }
                            awgWasReady = false
                        }
                    }
                    if (!awgReady) {
                        if (awgWasReady) {
                            relayRestartMutex.withLock {
                                relay?.resetUpstreamCircuitBreaker("awg_route_lost")
                                val invalidated = relay?.invalidateUpstreamSessions() ?: 0
                                KszEventLog.record(applicationContext, "mtproto_awg_route_lost", "WARN",
                                    mapOf("sessions" to invalidated.toString()))
                            }
                        }
                        awgWasReady = false
                        prefs.edit().putBoolean("ksz_mtproto_proxy_healthy", false)
                            .putString("ksz_mtproto_proxy_state", "WAITING_FOR_AWG")
                            .putString("ksz_mtproto_proxy_error", "Ожидаем восстановления туннеля AmneziaWG")
                            .apply()
                        delay(1_000)
                        continue
                    }
                    if (!awgWasReady) {
                        var routeRecovered = false
                        relayRestartMutex.withLock {
                            val now = SystemClock.elapsedRealtime()
                            if (lastAwgRouteRecoveryAtMs > 0L && now - lastAwgRouteRecoveryAtMs < 1_500L) {
                                // A concurrent underlay callback already completed this recovery.
                                awgWasReady = true
                                lastProbeAt = now
                                routeRecovered = true
                            } else if (AmneziaWgController.isRunning() &&
                                hasUsableAwgNetwork() && awaitAwgReadyForCandidateProbe()
                            ) {
                                awgRouteReadyAtMs = now
                                relay?.resetUpstreamCircuitBreaker("awg_route_restored")
                                val invalidated = relay?.invalidateUpstreamSessions() ?: 0
                                KszEventLog.record(applicationContext, "mtproto_awg_route_restored",
                                    details = mapOf("sessions" to invalidated.toString(), "listener_preserved" to "true"))
                                var recoveryProbe = MtProtoRelayProbeResult(false, 0L, "NOT_ATTEMPTED")
                                for (attempt in 1..3) {
                                    recoveryProbe = runHealthProbe(settings, timeoutMillis = 8_000)
                                    if (recoveryProbe.passed) break
                                    if (attempt < 3) delay(attempt * 1_000L)
                                }
                                prefs.edit()
                                    .putBoolean("ksz_mtproto_proxy_healthy", recoveryProbe.passed)
                                    .putString("ksz_mtproto_proxy_state", if (recoveryProbe.passed) "READY" else "DEGRADED")
                                    .putString("ksz_mtproto_proxy_error", if (recoveryProbe.passed) "" else recoveryProbe.detail.take(160))
                                    .apply()
                                KszEventLog.record(applicationContext,
                                    if (recoveryProbe.passed) "mtproto_awg_recovery_verified" else "mtproto_awg_recovery_probe_failed",
                                    if (recoveryProbe.passed) "INFO" else "WARN",
                                    mapOf("detail" to recoveryProbe.detail.take(100)))
                                lastAwgRouteRecoveryAtMs = SystemClock.elapsedRealtime()
                                awgWasReady = true
                                lastProbeAt = lastAwgRouteRecoveryAtMs
                                routeRecovered = true
                            }
                        }
                        if (!routeRecovered) {
                            prefs.edit().putBoolean("ksz_mtproto_proxy_healthy", false)
                                .putString("ksz_mtproto_proxy_state", "WAITING_FOR_AWG")
                                .putString("ksz_mtproto_proxy_error", "Ожидаем handshake и готовность маршрута AWG")
                                .apply()
                            delay(1_000)
                            continue
                        }
                        delay(1_000)
                        continue
                    }
                    if (relay?.isRunning() != true) {
                        relayRestartMutex.withLock {
                            if (relay?.isRunning() != true && AmneziaWgController.isRunning()) {
                                restartListener(settings, "WATCHDOG_LISTENER_DOWN")
                            }
                        }
                    }
                    prefs.edit().putInt("ksz_mtproto_proxy_clients", relay?.activeClientCount() ?: 0).apply()
                    if (SystemClock.elapsedRealtime() - lastProbeAt >= 20_000L) {
                        lastProbeAt = SystemClock.elapsedRealtime()
                        val health = runHealthProbe(settings)
                        prefs.edit()
                            .putBoolean("ksz_mtproto_proxy_healthy", health.passed)
                            .putString("ksz_mtproto_proxy_state", if (health.passed) "READY" else "DEGRADED")
                            .putString("ksz_mtproto_proxy_error", if (health.passed) "" else health.detail.take(160))
                            .apply()
                    }
                    delay(2_000)
                }
            }.onFailure {
                val reason = it.message ?: it.javaClass.simpleName
                PreferenceManager.getDefaultSharedPreferences(applicationContext).edit()
                    .putBoolean("ksz_mtproto_proxy_healthy", false)
                    .putString("ksz_mtproto_proxy_state", "FAILED")
                    .putString("ksz_mtproto_proxy_error", reason.take(160))
                    .apply()
                KszEventLog.record(applicationContext, "mtproto_awg_relay_failed", "ERROR", mapOf("reason" to reason.take(120)))
            }
            stopSelfResult(latestStartId)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        startupJob?.cancel()
        startupJob = null
        runCatching { relay?.close() }
        relay = null
        val connectivity = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager
        networkCallback?.let { callback -> runCatching { connectivity?.unregisterNetworkCallback(callback) } }
        networkCallback = null
        PreferenceManager.getDefaultSharedPreferences(applicationContext).edit()
            .putBoolean("ksz_mtproto_proxy_running", false)
            .putBoolean("ksz_mtproto_proxy_healthy", false)
            .putString("ksz_mtproto_proxy_state", "STOPPED")
            .putInt("ksz_mtproto_proxy_clients", 0)
            .apply()
        KszEventLog.record(applicationContext, "mtproto_awg_relay_stopped")
        scope.cancel()
        super.onDestroy()
    }

    /** Excludes VPN transports and fingerprints link/capability changes on the physical underlay. */
    private fun underlayDetails(
        caps: NetworkCapabilities,
        links: android.net.LinkProperties?,
    ): UnderlaySnapshot {
        val kind = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cell"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            else -> "unknown"
        }
        val addresses = links?.linkAddresses.orEmpty().map { it.address }
        val addressTexts = addresses.map { it.hostAddress }.sorted()
        val dnsServers = links?.dnsServers.orEmpty().map { it.hostAddress }.sorted()
        val hasIpv4 = addresses.any { it is java.net.Inet4Address && !it.isLinkLocalAddress }
        val hasIpv6 = addresses.any { it is java.net.Inet6Address && !it.isLinkLocalAddress }
        val fingerprint = buildString {
            append("validated=").append(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
            append("|ipv4=").append(hasIpv4)
            append("|ipv6=").append(hasIpv6)
            append("|addresses=").append(addressTexts.joinToString(","))
            append("|dns=").append(dnsServers.joinToString(","))
        }
        return UnderlaySnapshot(
            kind = kind,
            validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            fingerprint = fingerprint,
        )
    }

    private fun updateUnderlay(
        event: String,
        network: Network,
        caps: NetworkCapabilities,
        connectivity: ConnectivityManager,
    ) {
        val id = network.toString()
        val next = underlayDetails(caps, connectivity.getLinkProperties(network))
        val previous = physicalNetworkDetails.put(id, next)
        if (previous != next) {
            onUnderlayNetworkChanged(
                if (previous == null) event else "capabilities_changed",
                network,
                next,
            )
        }
    }

    private fun removeUnderlay(event: String, network: Network) {
        val previous = physicalNetworkDetails.remove(network.toString()) ?: return
        onUnderlayNetworkChanged(event, network, previous)
    }

    private fun isSelectedAwgVpn(
        network: Network,
        caps: NetworkCapabilities,
        connectivity: ConnectivityManager,
    ): Boolean {
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && vpnSessionId(caps) == "kszawg") return true
        @Suppress("DEPRECATION")
        val vpnCount = connectivity.allNetworks.count { candidate ->
            connectivity.getNetworkCapabilities(candidate)
                ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
        // Match the guarded legacy fallback used by socket binding: only a single VPN
        // network may be treated as AWG when the backend itself reports the tunnel UP.
        return vpnCount == 1 && AmneziaWgController.isTunnelUp()
    }

    private fun awgVpnDetails(
        caps: NetworkCapabilities,
        links: android.net.LinkProperties?,
    ): UnderlaySnapshot {
        val addresses = links?.linkAddresses.orEmpty().map { it.address.hostAddress }.sorted()
        val dnsServers = links?.dnsServers.orEmpty().map { it.hostAddress }.sorted()
        val session = vpnSessionId(caps) ?: "legacy_single_vpn"
        return UnderlaySnapshot(
            kind = "awg_vpn",
            validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            fingerprint = "session=$session|addresses=${addresses.joinToString(",")}|dns=${dnsServers.joinToString(",")}",
        )
    }

    private fun updateAwgVpnNetwork(
        event: String,
        network: Network,
        caps: NetworkCapabilities,
        connectivity: ConnectivityManager,
    ) {
        val id = network.toString()
        val next = awgVpnDetails(caps, connectivity.getLinkProperties(network))
        val previous = awgVpnNetworkDetails.put(id, next)
        if (previous != next) onAwgVpnNetworkChanged(event, network, next)
    }

    private fun removeAwgVpnNetwork(event: String, network: Network) {
        val previous = awgVpnNetworkDetails.remove(network.toString()) ?: return
        onAwgVpnNetworkChanged(event, network, previous)
    }

    private fun onAwgVpnNetworkChanged(event: String, network: Network, details: UnderlaySnapshot) {
        awgRouteChangePending.set(true)
        KszEventLog.record(this, "mtproto_awg_vpn_network_changed", "WARN", mapOf(
            "event" to event,
            "network" to network.toString(),
            "validated" to details.validated.toString(),
            "session" to if (details.fingerprint.contains("session=kszawg")) "kszawg" else "single_vpn",
        ))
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
        val manager = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: throw java.net.UnknownHostException("AWG_CONNECTIVITY_MANAGER_UNAVAILABLE")
        @Suppress("DEPRECATION")
        val vpnNetworks = manager.allNetworks.mapNotNull { network ->
            val caps = manager.getNetworkCapabilities(network) ?: return@mapNotNull null
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) network to caps else null
        }
        val exactMatches = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            vpnNetworks.filter { (_, caps) -> vpnSessionId(caps) == "kszawg" }
        } else emptyList()
        val network = when {
            exactMatches.size == 1 -> exactMatches.single().first
            exactMatches.size > 1 -> null
            vpnNetworks.size == 1 && AmneziaWgController.isTunnelUp() -> vpnNetworks.single().first
            else -> null
        } ?: throw java.net.UnknownHostException("AWG_VPN_NETWORK_UNAVAILABLE_FOR_DNS")
        val addresses = network.getAllByName(host)
        if (addresses.isEmpty()) throw java.net.UnknownHostException("AWG_DNS_EMPTY_RESPONSE")
        KszEventLog.record(this, "mtproto_awg_dns_resolved", details = mapOf(
            "endpoint" to host,
            "address_count" to addresses.size.toString(),
            "network" to "kszawg",
        ))
        return addresses
    }

    private fun prepareAwgSocket(socket: java.net.Socket): Boolean {
        if (!AmneziaWgController.isTunnelUp()) {
            recordRouteFailure("awg_tunnel_not_up", "pre_bind")
            return false
        }
        val manager = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: run {
                recordRouteFailure("connectivity_manager_unavailable", "lookup")
                return false
            }
        @Suppress("DEPRECATION")
        val vpnNetworks = manager.allNetworks.mapNotNull { network ->
            val caps = manager.getNetworkCapabilities(network) ?: return@mapNotNull null
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) network to caps else null
        }
        val exactMatches = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            vpnNetworks.filter { (_, caps) -> vpnSessionId(caps) == "kszawg" }
        } else emptyList()
        // This callback-backed state is lock-free; isRunning() can wait on connect()'s lock.
        val awgNetwork = when {
            exactMatches.size == 1 -> exactMatches.single().first
            exactMatches.size > 1 -> null
            vpnNetworks.size == 1 && AmneziaWgController.isTunnelUp() -> vpnNetworks.single().first
            else -> null
        }
        if (awgNetwork == null) {
            val reason = if (vpnNetworks.isEmpty()) "awg_vpn_network_not_found"
                else if (vpnNetworks.size > 1) "ambiguous_vpn_networks"
                else "awg_session_id_mismatch"
            val sessions = vpnNetworks.map { (_, caps) -> vpnSessionId(caps) ?: "<null>" }.joinToString(",")
            recordRouteFailure(reason, "lookup", mapOf(
                "vpn_candidates" to vpnNetworks.size.toString(),
                "session_ids" to sessions.take(120),
                "exact_matches" to exactMatches.size.toString(),
            ))
            // Do not open even a SYN on the physical underlay when AWG binding
            // cannot be proven. A post-connect check is too late to prevent leakage.
            return false
        }
        val bindingStage = if (exactMatches.size == 1) "exact_awg_network" else "single_vpn_fallback"
        for (attempt in 1..3) {
            try {
                awgNetwork.bindSocket(socket)
                KszEventLog.record(this, "mtproto_awg_socket_bound", details = mapOf(
                    "stage" to bindingStage,
                    "session" to (if (bindingStage == "exact_awg_network") "kszawg" else "single_vpn_candidate"),
                    "vpn_candidates" to vpnNetworks.size.toString(),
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

    /** Serialize all end-to-end checks so a slow probe cannot overlap the next one. */
    private suspend fun runHealthProbe(
        settings: MtProtoProxySettings,
        timeoutMillis: Int = 25_000,
    ): MtProtoRelayProbeResult =
        healthProbeMutex.withLock {
            MtProtoProxyHealthProbe.probe(settings, timeoutMillis = timeoutMillis, context = applicationContext)
        }

    /** Wait at most 10 seconds for both the AWG Network and a peer handshake. */
    private fun awaitAwgReadyForCandidateProbe(): Boolean {
        val deadline = SystemClock.elapsedRealtime() + 10_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            if (hasUsableAwgNetwork()) {
                val age = handshakeAge()
                if (age != "never" && age != "unavailable") return true
            }
            try { Thread.sleep(250L) } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        KszEventLog.record(applicationContext, "mtproto_dc_diagnostic_summary", "WARN", mapOf(
            "result" to "tunnel_down",
            "stage" to "L1",
            "handshake_age_s" to handshakeAge(),
        ))
        return false
    }

    /** The physical network can appear before Android has rebuilt the AWG VPN Network. */
    private fun hasUsableAwgNetwork(): Boolean {
        if (!AmneziaWgController.isTunnelUp()) return false
        val manager = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        @Suppress("DEPRECATION")
        val vpnNetworks = manager.allNetworks.mapNotNull { network ->
            val caps = manager.getNetworkCapabilities(network) ?: return@mapNotNull null
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) network to caps else null
        }
        val exactMatches = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            vpnNetworks.filter { (_, caps) -> vpnSessionId(caps) == "kszawg" }
        } else emptyList()
        return exactMatches.size == 1 || (exactMatches.isEmpty() && vpnNetworks.size == 1)
    }

    private fun onUnderlayNetworkChanged(
        event: String,
        network: Network,
        knownDetails: UnderlaySnapshot? = null,
    ) {
        val id = network.toString()
        val connectivity = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager
        val capabilities = connectivity?.getNetworkCapabilities(network)
        val details = knownDetails ?: capabilities?.let {
            underlayDetails(it, connectivity?.getLinkProperties(network))
        } ?: UnderlaySnapshot("unknown", false, "")
        val kind = details.kind
        val validated = details.validated
        KszEventLog.record(this, "mtproto_underlay_network_changed", "WARN",
            mapOf("event" to event, "network" to id, "kind" to kind, "validated" to validated.toString()))
        relay?.resetUpstreamCircuitBreaker("underlay_network_changed")
        scope.launch {
            // Collapse bursts of Android callbacks (available/capabilities/lost)
            // into one recovery attempt, then serialize against the watchdog.
            delay(1_500)
            relayRestartMutex.withLock {
                val now = SystemClock.elapsedRealtime()
                if (now - lastUnderlayRecoveryAt < 1_500L) return@withLock
                if (lastAwgRouteRecoveryAtMs > 0L && now - lastAwgRouteRecoveryAtMs < 1_500L) return@withLock
                lastUnderlayRecoveryAt = now
                if (!AmneziaWgController.isRunning() || relay == null) return@withLock
                val prefs = PreferenceManager.getDefaultSharedPreferences(applicationContext)
                if (physicalNetworkDetails.values.none { it.validated }) {
                    prefs.edit().putBoolean("ksz_mtproto_proxy_healthy", false)
                        .putString("ksz_mtproto_proxy_state", "WAITING_FOR_NETWORK")
                        .putString("ksz_mtproto_proxy_error", "Ожидаем подтверждённый доступ к интернету")
                        .apply()
                    KszEventLog.record(applicationContext, "mtproto_recovery_waiting_for_validated_underlay", "WARN")
                    return@withLock
                }
                prefs.edit().putBoolean("ksz_mtproto_proxy_healthy", false)
                    .putString("ksz_mtproto_proxy_state", "RECOVERING")
                    .putString("ksz_mtproto_proxy_error", "Смена сети: проверяем маршрут через AmneziaWG")
                    .apply()
                runCatching {
                    val secret = MtProtoSecretStore(prefs).loadOrCreate()
                    val settings = MtProtoProxySettings(secretHex = secret)

                    // Android may report the new Wi-Fi/cellular network before the
                    // AWG VPN Network and its routes are ready. Do not probe during
                    // that gap: wait for a uniquely identifiable, live AWG network.
                    var routeReady = false
                    for (check in 0 until 60) {
                        if (hasUsableAwgNetwork()) {
                            routeReady = true
                            break
                        }
                        delay(500)
                    }
                    if (!routeReady) {
                        throw java.io.IOException("AWG_ROUTE_NOT_READY_AFTER_UNDERLAY_CHANGE")
                    }
                    awgRouteReadyAtMs = SystemClock.elapsedRealtime()
                    relay?.resetUpstreamCircuitBreaker("awg_route_ready_after_handover")
                    KszEventLog.record(applicationContext, "mtproto_awg_route_ready_after_handover")

                    // A successful route rebuild does not migrate sockets that were
                    // already bound to the old Android underlay. Drop accepted client
                    // sessions so their upstream transports close, but preserve the
                    // loopback listener and its stable local port for Telegram.
                    val invalidatedSessions = relay?.invalidateUpstreamSessions() ?: 0
                    KszEventLog.record(applicationContext, "mtproto_awg_stale_sessions_invalidated",
                        details = mapOf(
                            "reason" to "underlay_network_changed",
                            "sessions" to invalidatedSessions.toString(),
                            "listener_preserved" to "true",
                        ))

                    // Probe only after the listener and all future upstream sockets
                    // are attached to the newly available AWG route.
                    var probe = MtProtoRelayProbeResult(false, 0L, "NOT_ATTEMPTED")
                    for (attempt in 1..3) {
                        probe = runHealthProbe(settings, timeoutMillis = 8_000)
                        if (probe.passed) break
                        if (attempt < 3) delay(attempt * 1_000L)
                    }
                    prefs.edit()
                        .putBoolean("ksz_mtproto_proxy_healthy", probe.passed)
                        .putString("ksz_mtproto_proxy_state", if (probe.passed) "READY" else "DEGRADED")
                        .putString("ksz_mtproto_proxy_error", if (probe.passed) "" else probe.detail.take(160))
                        .apply()
                    lastAwgRouteRecoveryAtMs = SystemClock.elapsedRealtime()
                    if (!probe.passed) {
                        KszEventLog.record(applicationContext, "mtproto_network_recovery_probe_exhausted", "WARN",
                            mapOf("detail" to probe.detail.take(100)))
                    }
                }.onFailure { error ->
                    prefs.edit().putString("ksz_mtproto_proxy_state", "RECOVERY_FAILED")
                        .putString("ksz_mtproto_proxy_error", (error.message ?: error.javaClass.simpleName).take(160)).apply()
                    KszEventLog.record(applicationContext, "mtproto_network_recovery_failed", "ERROR",
                        mapOf("reason" to (error.message ?: error.javaClass.simpleName).take(120)))
                }
            }
        }
    }

    @Synchronized
    private fun restartListener(settings: MtProtoProxySettings, reason: String) {
        runCatching { relay?.close() }
        val replacement = MtProtoProxyServer(
            settings = settings,
            prepareSocket = { socket -> prepareAwgSocket(socket) },
            verifyConnected = { socket -> verifyAwgSocketSource(socket) },
            resolveHost = { host -> resolveAwgHost(host) },
            connectTimeoutMillis = 6_000,
            eventContext = applicationContext,
            mtProxyEndpoint = MtProxyEndpointStore(
                PreferenceManager.getDefaultSharedPreferences(applicationContext)
            ).load(),
            awaitUpstreamReady = { awaitAwgReadyForCandidateProbe() },
        )
        replacement.start()
        relay = replacement
        KszEventLog.record(applicationContext, "mtproto_awg_relay_restarted", "WARN", mapOf("reason" to reason))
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
