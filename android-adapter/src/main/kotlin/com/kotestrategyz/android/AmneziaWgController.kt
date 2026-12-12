package com.kotestrategyz.android

import android.content.Context
import android.net.VpnService
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import com.kotestrategyz.core.VpnConfigParser
import io.github.dovecoteescapee.byedpi.services.ServiceManager
import io.github.dovecoteescapee.byedpi.services.appStatus
import io.github.dovecoteescapee.byedpi.data.AppStatus
import org.amnezia.awg.backend.GoBackend
import org.amnezia.awg.backend.Tunnel
import org.amnezia.awg.config.Config
import java.io.BufferedReader
import java.io.StringReader
import java.net.InetAddress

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
    @Volatile private var backend: GoBackend? = null
    @Volatile private var state: Tunnel.State = Tunnel.State.DOWN
    @Volatile private var configuredEndpoint: String? = null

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

    fun isRunning(): Boolean = synchronized(lock) {
        val current = backend ?: return@synchronized false
        runCatching { current.getState(tunnel) == Tunnel.State.UP }.getOrDefault(false)
    }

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

    /**
     * Returns the backend's last-handshake Unix timestamp in seconds.
     * Values -1/-2/-3 retain the upstream backend's parse/error/inactive meanings;
     * zero means the peer has not completed a handshake yet.
     */
    fun lastHandshakeEpochSeconds(): Long = synchronized(lock) {
        val current = backend ?: return@synchronized -3L
        runCatching { current.getLastHandshake(tunnel) }.getOrDefault(-2L)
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
        val config = Config.parse(BufferedReader(StringReader(configText)))
        try {
            validateDnsRoutes(config)
            validateFullIpRoutes(context, config)
            KszEventLog.record(
                context,
                "awg_dns_route_validated",
                details = mapOf("dns_server_count" to config.getInterface().getDnsServers().size.toString())
            )
            KszEventLog.record(context, "awg_ip_routes_validated")
        } catch (error: IllegalStateException) {
            val event = if (error.message?.startsWith("AWG_IP_") == true) {
                "awg_ip_route_rejected"
            } else {
                "awg_dns_route_rejected"
            }
            KszEventLog.record(
                context,
                event,
                "ERROR",
                mapOf("reason" to (error.message ?: "ROUTE_POLICY_FAILED"))
            )
            throw error
        }
        KszEventLog.record(context, "awg_config_validated")
        // Keep only the public peer endpoint for diagnostics; never retain private keys.
        configuredEndpoint = Regex("(?im)^\\s*Endpoint\\s*=\\s*([^\\s#]+)").find(configText)?.groupValues?.get(1)

        // Android permits one active VpnService TUN per app/user. Stop either
        // KSZ mode and wait for its own service status to confirm teardown.
        KszEventLog.record(context, "awg_connect_requested")
        stopByeDpiAndAwait(context.applicationContext)

        val activeBackend = backend ?: GoBackend(context.applicationContext).also { backend = it }
        check(activeBackend.getState(tunnel) != Tunnel.State.UP) {
            "AMNEZIAWG_ALREADY_RUNNING"
        }
        try {
            activeBackend.setState(tunnel, Tunnel.State.UP, config)
            check(activeBackend.getState(tunnel) == Tunnel.State.UP && state == Tunnel.State.UP) {
                "AMNEZIAWG_DID_NOT_START"
            }
            KszEventLog.record(context, "awg_connected")
            // The local relay can use AWG only when the profile routes Telegram's
            // IPv4 endpoints through the tunnel. Refuse to claim AWG fallback for split
            // profiles that do not cover those destinations.
            if (routesAllIpv4ThroughAwg(configText)) {
                runCatching { AmneziaMtProtoRelayService.start(context.applicationContext) }
                    .onFailure { KszEventLog.record(context, "mtproto_awg_relay_start_failed", "WARN", mapOf("reason" to it.javaClass.simpleName)) }
            } else {
                KszEventLog.record(context, "mtproto_awg_relay_skipped", "WARN", mapOf("reason" to "AWG_PROFILE_DOES_NOT_ROUTE_ALL_IPV4"))
            }
        } catch (error: Exception) {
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
            state = Tunnel.State.DOWN
            throw error
        }
    }

    /**
     * Android installs Interface.DNS as the VPN's DNS servers, but DNS packets
     * only reach the AWG peer when a peer AllowedIPs route covers each server.
     * Fail closed instead of advertising a DNS server that would escape via the
     * physical underlay or become unreachable through this tunnel.
     */
    private fun validateDnsRoutes(config: Config) {
        val dnsServers = config.getInterface().getDnsServers()
        check(dnsServers.isNotEmpty()) { "AWG_DNS_SERVER_REQUIRED" }

        val allowedNetworks = config.getPeers().flatMap { it.getAllowedIps() }
        val unrouted = dnsServers.filterNot { dns ->
            allowedNetworks.any { network ->
                isAddressInNetwork(dns, network.getAddress(), network.getMask())
            }
        }
        check(unrouted.isEmpty()) {
            "AWG_DNS_SERVER_NOT_ROUTED_THROUGH_TUNNEL"
        }
    }

    /**
     * Point 4 fail-closed gate: do not establish an AWG tunnel if either IP
     * family can still use an unprotected physical default route. Android
     * app-level include/exclude rules remain a separate, explicit user policy.
     *
     * This validates configured peer routes before activation; it does NOT
     * replace Android Always-on VPN + lockdown, which the user must enable in
     * system settings to keep traffic blocked after the VPN process/service dies.
     */
    private fun validateFullIpRoutes(context: Context, config: Config) {
        val networks = config.getPeers().flatMap { it.getAllowedIps() }
        val requiredFamilies = requiredUnderlayIpFamilies(context)
        check(!requiredFamilies.first || hasFullFamilyRoute(networks, 4)) {
            "AWG_IPv4_DEFAULT_ROUTE_REQUIRED"
        }
        check(!requiredFamilies.second || hasFullFamilyRoute(networks, 16)) {
            "AWG_IPv6_DEFAULT_ROUTE_REQUIRED"
        }
        // When Android cannot expose a physical default route, requiredUnderlayIpFamilies
        // deliberately returns both families: uncertainty must not silently weaken the gate.
    }

    /**
     * Detect IP families that have a default route on a non-VPN underlay.
     * IPv4-only and IPv6-only networks should not be rejected for lacking an
     * impossible route; any family with a physical default route must be covered
     * by AWG AllowedIPs before the tunnel is activated.
     *
     * If the underlay cannot be identified, require both families (fail closed).
     */
    @Suppress("DEPRECATION")
    private fun requiredUnderlayIpFamilies(context: Context): Pair<Boolean, Boolean> {
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return true to true
        val underlayRoutes = runCatching {
            connectivity.allNetworks.asSequence()
                .filter { network ->
                    val capabilities = connectivity.getNetworkCapabilities(network)
                    capabilities != null &&
                        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                        !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                }
                .mapNotNull { network -> connectivity.getLinkProperties(network) }
                .flatMap { properties -> properties.routes.asSequence() }
                .filter { it.isDefaultRoute }
                .toList()
        }.getOrNull() ?: return true to true
        if (underlayRoutes.isEmpty()) return true to true

        // Consider every active physical underlay (for example Wi-Fi and cellular),
        // not just whichever network ConnectivityManager enumerates first.
        val hasIpv4Default = underlayRoutes.any { it.destination.address.address.size == 4 }
        val hasIpv6Default = underlayRoutes.any { it.destination.address.address.size == 16 }
        return hasIpv4Default to hasIpv6Default
    }

    private fun hasFullFamilyRoute(networks: List<org.amnezia.awg.config.InetNetwork>, addressBytes: Int): Boolean {
        val family = networks.filter { it.getAddress().address.size == addressBytes }
        if (family.any { it.getMask() == 0 && it.getAddress().address.all { byte -> byte.toInt() == 0 } }) {
            return true
        }
        // Also accept the canonical pair of /1 routes covering the full family.
        val halves = family.filter { it.getMask() == 1 }
        val hasLower = halves.any { it.getAddress().address.all { byte -> byte.toInt() == 0 } }
        val hasUpper = halves.any { route ->
            val bytes = route.getAddress().address
            bytes.isNotEmpty() && (bytes[0].toInt() and 0xff) == 0x80 &&
                bytes.drop(1).all { it.toInt() == 0 }
        }
        return hasLower && hasUpper
    }

    private fun isAddressInNetwork(
        address: InetAddress,
        networkAddress: InetAddress,
        prefixLength: Int
    ): Boolean {
        val addressBytes = address.address
        val networkBytes = networkAddress.address
        if (addressBytes.size != networkBytes.size || prefixLength !in 0..(addressBytes.size * 8)) {
            return false
        }

        val fullBytes = prefixLength / 8
        val remainingBits = prefixLength % 8
        for (index in 0 until fullBytes) {
            if (addressBytes[index] != networkBytes[index]) return false
        }
        if (remainingBits == 0) return true

        val mask = (0xff shl (8 - remainingBits)) and 0xff
        return (addressBytes[fullBytes].toInt() and 0xff and mask) ==
            (networkBytes[fullBytes].toInt() and 0xff and mask)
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
        val activeBackend = backend ?: run {
            context?.let { KszEventLog.record(it, "awg_disconnect_requested_but_inactive", "WARN") }
            return@synchronized
        }
        context?.let {
            KszEventLog.record(it, "awg_disconnect_requested")
            AmneziaMtProtoRelayService.stop(it.applicationContext)
        }
        if (runCatching { activeBackend.getState(tunnel) == Tunnel.State.UP }.getOrDefault(false)) {
            activeBackend.setState(tunnel, Tunnel.State.DOWN, null)
        }
        state = Tunnel.State.DOWN
        configuredEndpoint = null
        context?.let { KszEventLog.record(it, "awg_disconnected") }
}
}
