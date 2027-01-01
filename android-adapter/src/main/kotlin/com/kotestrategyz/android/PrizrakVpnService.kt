package com.kotestrategyz.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.IBinder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Experimental Prizrak VPN owner in the dedicated :prizrak process.
 * The service transfers the Android TUN descriptor exactly once to Core.
 */
class PrizrakVpnService : VpnService() {
    private lateinit var connectivity: ConnectivityManager
    private lateinit var native: PrizrakCoreNative
    private val candidates = ConcurrentHashMap<Network, NetworkCapabilities>()
    private val generation = AtomicLong(0L)
    private val underlayLock = Any()
    @Volatile private var selected: Network? = null
    @Volatile private var callback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var coreStarted = false
    @Volatile private var stopping = false

    private val controlMessenger by lazy {
        Messenger(Handler(Looper.getMainLooper()) { message ->
            val response = Message.obtain(null, message.what)
            val payload = Bundle()
            try {
                when (message.what) {
                    MSG_GET_PROXY_GROUPS -> {
                        val snapshot = native.proxyGroups() ?: "{}"
                        val failed = snapshot.contains("\\\"error\\\":")
                        KszEventLog.record(this, if (failed) "prizrak_proxy_catalogue_failed" else "prizrak_proxy_catalogue_read",
                            if (failed) "ERROR" else "INFO",
                            mapOf("service" to "PrizrakCore", "result" to if (failed) "failed" else "available"))
                        payload.putString("result", snapshot)
                    }
                    MSG_SELECT_PROXY -> {
                        val group = message.data.getString("group").orEmpty()
                        val node = message.data.getString("node").orEmpty()
                        val error = native.selectProxy(group, node)
                        KszEventLog.record(this, if (error == null) "prizrak_proxy_selected" else "prizrak_proxy_selection_failed",
                            if (error == null) "INFO" else "ERROR",
                            mapOf("service" to "PrizrakCore", "group" to group.take(80),
                                "node" to node.take(80), "result" to if (error == null) "selected" else "failed"))
                        payload.putString("error", error)
                    }
                    else -> payload.putString("error", "Unsupported Prizrak control request")
                }
            } catch (failure: Exception) {
                payload.putString("error", failure.message ?: failure.javaClass.simpleName)
            }
            response.data = payload
            runCatching { message.replyTo?.send(response) }
            true
        })
    }

    override fun onBind(intent: Intent?): IBinder? =
        if (intent?.action == ACTION_BIND_CONTROL) controlMessenger.binder else super.onBind(intent)

    override fun onCreate() {
        super.onCreate()
        connectivity = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        native = PrizrakCoreNative()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                KszEventLog.record(this, "prizrak_stop_requested", details = mapOf("service" to "PrizrakVpnService"))
                stopCoreAndVpn()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                KszEventLog.record(this, "prizrak_start_requested", details = mapOf("service" to "PrizrakVpnService"))
                startForeground(NOTIFICATION_ID, notification())
                val config = intent.getStringExtra(EXTRA_CONFIG_JSON)
                if (config.isNullOrBlank() || config.length > MAX_CONFIG_CHARS) {
                    Log.e(TAG, "Refusing Prizrak start: missing or oversized Core config")
                    KszEventLog.record(this, "prizrak_start_rejected", "ERROR", mapOf("reason" to if (config.isNullOrBlank()) "missing_config" else "config_oversized"))
                    getSharedPreferences("ksz_prizrak", MODE_PRIVATE).edit()
                        .putString("last_start_status", "failed")
                        .putString("last_start_error", if (config.isNullOrBlank()) "Профиль отсутствует" else "Профиль превышает допустимый размер")
                        .commit()
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                if (!coreStarted) {
                    getSharedPreferences("ksz_prizrak", MODE_PRIVATE).edit()
                        .putString("last_start_status", "starting")
                        .remove("last_start_error")
                        .commit()
                    KszEventLog.record(this, "prizrak_starting", details = mapOf("service" to "PrizrakVpnService", "config_bytes" to config.toByteArray(Charsets.UTF_8).size.toString()))
                    try {
                        startCoreAndVpn(config)
                    } catch (failure: Throwable) {
                        if (failure is VirtualMachineError || failure is ThreadDeath) throw failure
                        Log.e(TAG, "Prizrak startup failed", failure)
                        KszEventLog.record(this, "prizrak_start_failed", "ERROR", mapOf("service" to "PrizrakVpnService", "error_type" to failure.javaClass.simpleName, "stage" to "core_start"))
                        getSharedPreferences("ksz_prizrak", MODE_PRIVATE).edit()
                            .putString("last_start_status", "failed")
                            .putString("last_start_error", failure.message ?: failure.javaClass.simpleName)
                            .commit()
                        runCatching { callback?.let(connectivity::unregisterNetworkCallback) }
                        callback = null
                        candidates.clear()
                        val failedGeneration = generation.incrementAndGet()
                        runCatching { KszPhysicalNetworkSocketBinder.clearSelectedNetwork(failedGeneration) }
                        runCatching { native.clearUnderlay(failedGeneration) }
                        // start() may have initialized part of Core before returning an error.
                        runCatching { native.stop() }
                        coreStarted = false
                        selected = null
                        // onDestroy() must not overwrite the actionable "failed" state with "stopped".
                        getSharedPreferences("ksz_prizrak", MODE_PRIVATE).edit()
                            .putString("last_start_status", "failed")
                            .putString("last_start_error", failure.message ?: failure.javaClass.simpleName)
                            .commit()
                        stopping = true
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf(startId)
                    }
                }
                return START_NOT_STICKY
            }
            else -> {
                stopSelf(startId)
                return START_NOT_STICKY
            }
        }
    }

    private fun startCoreAndVpn(configText: String) {
        check(VpnService.prepare(this) == null) { "Android VPN permission has not been granted" }
        assertNoExistingVpnOwner()
        registerPhysicalNetworkCallback()
        synchronized(underlayLock) {
            val initial = choosePhysicalNetwork()
                ?: error("No validated physical Wi-Fi/cellular/Ethernet network is available")
            if (selected != initial) publishUnderlay(initial)
        }

        val tun = Builder()
            .setSession("KSZ Prizrak")
            .setMtu(TUN_MTU)
            .addAddress(java.net.InetAddress.getByName(IPV4_TUN_ADDRESS), 30)
            .addAddress(java.net.InetAddress.getByName(IPV6_TUN_ADDRESS), 126)
            .addRoute(java.net.InetAddress.getByName("0.0.0.0"), 0)
            .addRoute(java.net.InetAddress.getByName("::"), 0)
            .addDnsServer(java.net.InetAddress.getByName(IPV4_DNS_ADDRESS))
            .addDnsServer(java.net.InetAddress.getByName(IPV6_DNS_ADDRESS))
            .establish() ?: error("VpnService.Builder.establish() returned null")

        // detachFd transfers ownership; Core's sing-tun closes this descriptor.
        val tunFd = tun.detachFd()
        KszEventLog.record(this, "prizrak_tun_established", details = mapOf("service" to "PrizrakVpnService", "stage" to "tun_establish"))
        val startError = native.start(configText.toByteArray(Charsets.UTF_8), tunFd)
        if (startError != null) {
            KszEventLog.record(this, "prizrak_core_rejected_profile", "ERROR", mapOf("service" to "PrizrakCore", "stage" to "config_parse_or_apply"))
            error("Prizrak Core rejected profile: $startError")
        }
        coreStarted = true
        getSharedPreferences("ksz_prizrak", MODE_PRIVATE).edit()
            .putString("last_start_status", "running")
            .remove("last_start_error")
            .commit()
        KszEventLog.record(this, "prizrak_core_started", details = mapOf("service" to "PrizrakCore", "result" to "running"))
        Log.i(TAG, "Prizrak Core started with physical underlay")
    }

    /** Refuse to revoke an already-running AWG/ByeDPI VPN owner. */
    private fun assertNoExistingVpnOwner() {
        @Suppress("DEPRECATION")
        val vpnPresent = connectivity.allNetworks.any { network ->
            connectivity.getNetworkCapabilities(network)
                ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
        check(!vpnPresent) { "Another Android VPN currently owns the TUN slot" }
    }

    private fun registerPhysicalNetworkCallback() {
        @Suppress("DEPRECATION")
        connectivity.allNetworks.forEach { updateCandidate(it) }
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = refreshCandidate(network)
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (isPhysicalValidated(caps)) candidates[network] = caps else candidates.remove(network)
                reselectUnderlay()
            }
            override fun onLinkPropertiesChanged(network: Network, properties: android.net.LinkProperties) {
                updateCandidate(network)
                reselectUnderlay()
            }
            override fun onLost(network: Network) {
                candidates.remove(network)
                reselectUnderlay()
            }
        }
        callback = cb
        connectivity.registerNetworkCallback(
            NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),
            cb,
        )
        reselectUnderlay()
    }

    private fun refreshCandidate(network: Network) {
        updateCandidate(network)
        reselectUnderlay()
    }

    private fun updateCandidate(network: Network) {
        val caps = connectivity.getNetworkCapabilities(network)
        if (caps != null && isPhysicalValidated(caps) &&
            connectivity.getLinkProperties(network)?.linkAddresses?.isNotEmpty() == true
        ) candidates[network] = caps else candidates.remove(network)
    }

    private fun isPhysicalValidated(caps: NetworkCapabilities): Boolean =
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
            (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))

    private fun choosePhysicalNetwork(): Network? {
        val current = selected
        if (current != null && candidates.containsKey(current) && hasUsableLinks(current)) return current
        val active = connectivity.activeNetwork
        if (active != null && candidates.containsKey(active) && hasUsableLinks(active)) return active
        return candidates.keys.filter(::hasUsableLinks).sortedWith(compareBy<Network> { network ->
            val caps = candidates[network]
            when {
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> 0
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> 1
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> 2
                else -> 3
            }
        }.thenBy { it.toString() }).firstOrNull()
    }

    private fun hasUsableLinks(network: Network): Boolean =
        connectivity.getLinkProperties(network)?.linkAddresses?.isNotEmpty() == true

    private fun reselectUnderlay() = synchronized(underlayLock) {
        if (stopping || !::native.isInitialized) return@synchronized
        try {
            val next = choosePhysicalNetwork()
            if (next == selected) return@synchronized
            if (next == null) {
                val nextGeneration = generation.incrementAndGet()
                KszPhysicalNetworkSocketBinder.clearSelectedNetwork(nextGeneration)
                native.clearUnderlay(nextGeneration)
                selected = null
                Log.w(TAG, "No validated physical underlay; Core sockets are fail-closed")
            } else {
                publishUnderlay(next)
            }
        } catch (failure: Exception) {
            failClosedUnderlay(failure)
        }
    }

    /** Stop cleanly when an underlay transition fails; never kill the whole app process. */
    private fun failClosedUnderlay(failure: Exception) {
        Log.e(TAG, "Physical underlay transition failed; stopping Prizrak fail-closed", failure)
        KszEventLog.record(this, "prizrak_underlay_failed", "ERROR", mapOf("service" to "PrizrakCore", "stage" to "underlay_transition", "error_type" to failure.javaClass.simpleName))
        val message = failure.message ?: failure.javaClass.simpleName
        runCatching { callback?.let(connectivity::unregisterNetworkCallback) }
        callback = null
        candidates.clear()
        val invalidGeneration = generation.incrementAndGet()
        runCatching { KszPhysicalNetworkSocketBinder.clearSelectedNetwork(invalidGeneration) }
        runCatching { native.clearUnderlay(invalidGeneration) }
        if (coreStarted) runCatching { native.stop() }
        coreStarted = false
        selected = null
        getSharedPreferences("ksz_prizrak", MODE_PRIVATE).edit()
            .putString("last_start_status", "failed")
            .putString("last_start_error", "Underlay transition failed: $message")
            .commit()
        stopping = true
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun publishUnderlay(network: Network) = synchronized(underlayLock) {
        val nextGeneration = generation.incrementAndGet()
        val result = KszPhysicalNetworkSocketBinder.publishSelectedNetwork(
            connectivity, network, nextGeneration,
        )
        if (result != KszPhysicalNetworkSocketBinder.OK) {
            KszPhysicalNetworkSocketBinder.clearSelectedNetwork(generation.incrementAndGet())
            native.clearUnderlay(generation.get())
            selected = null
            error("Physical underlay rejected by binder (result=$result)")
        }
        val networkId = network.hashCode() and Int.MAX_VALUE
        val nativeResult = native.registerUnderlay(this, networkId, nextGeneration)
        if (nativeResult != 0) {
            val invalidGeneration = generation.incrementAndGet()
            KszPhysicalNetworkSocketBinder.clearSelectedNetwork(invalidGeneration)
            native.clearUnderlay(invalidGeneration)
            selected = null
            error("JNI underlay registration failed (result=$nativeResult)")
        }
        selected = network
        KszEventLog.record(this, "prizrak_underlay_selected", details = mapOf("service" to "PrizrakCore", "network" to networkId.toString(), "attempt" to nextGeneration.toString()))
        Log.i(TAG, "Prizrak underlay selected networkId=$networkId generation=$nextGeneration")
    }

    private fun stopCoreAndVpn() = synchronized(underlayLock) {
        if (stopping) return@synchronized
        stopping = true
        runCatching { callback?.let(connectivity::unregisterNetworkCallback) }
        callback = null
        candidates.clear()
        val nextGeneration = generation.incrementAndGet()
        runCatching { KszPhysicalNetworkSocketBinder.clearSelectedNetwork(nextGeneration) }
        runCatching { native.clearUnderlay(nextGeneration) }
        if (coreStarted) {
            val stopError = native.stop()
            if (stopError != null) {
                Log.e(TAG, "Core shutdown did not confirm TUN close: $stopError; killing dedicated process")
                Process.killProcess(Process.myPid())
            }
            coreStarted = false
        }
        selected = null
        KszEventLog.record(this, "prizrak_stopped", details = mapOf("service" to "PrizrakVpnService", "result" to "stopped"))
        getSharedPreferences("ksz_prizrak", MODE_PRIVATE).edit()
            .putString("last_start_status", "stopped")
            .commit()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        Process.killProcess(Process.myPid())
    }

    override fun onRevoke() {
        stopCoreAndVpn()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopCoreAndVpn()
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "KSZ Prizrak", NotificationManager.IMPORTANCE_LOW),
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
        return builder.setContentTitle("KSZ · Prizrak")
            .setContentText("Сетевой движок активен")
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val ACTION_START = "com.kotestrategyz.android.PRIZRAK_START"
        const val ACTION_STOP = "com.kotestrategyz.android.PRIZRAK_STOP"
        const val ACTION_BIND_CONTROL = "com.kotestrategyz.android.PRIZRAK_BIND_CONTROL"
        const val MSG_GET_PROXY_GROUPS = 7310
        const val MSG_SELECT_PROXY = 7311
        const val EXTRA_CONFIG_JSON = "com.kotestrategyz.android.PRIZRAK_CONFIG_JSON"
        private const val TAG = "KSZ-Prizrak"
        private const val CHANNEL_ID = "ksz_prizrak"
        private const val NOTIFICATION_ID = 7304
        private const val MAX_CONFIG_CHARS = 2 shl 20
        private const val TUN_MTU = 1500
        private const val IPV4_TUN_ADDRESS = "10.77.0.1"
        private const val IPV6_TUN_ADDRESS = "fd77:77::1"
        private const val IPV4_DNS_ADDRESS = "10.77.0.2"
        private const val IPV6_DNS_ADDRESS = "fd77:77::2"
    }
}
