package com.kotestrategyz.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import com.kotestrategyz.core.AwgConfigRuntime
import com.kotestrategyz.core.AwgProbeTarget
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Android implementation of the portable AWG apply transaction.
 *
 * The probe is network-bound to the uniquely identified KSZ AWG VPN Network
 * and verifies that the socket's local address belongs to that VPN interface.
 * It deliberately does not accept a physical-underlay success as proof.
 */
private fun isFreshAwgHandshake(
    handshakeEpochSeconds: Long,
    startedAtEpochSeconds: Long,
    previousEpochSeconds: Long,
): Boolean = handshakeEpochSeconds > 0L &&
    handshakeEpochSeconds >= startedAtEpochSeconds &&
    handshakeEpochSeconds > previousEpochSeconds

class AndroidAwgConfigRuntime(
    context: Context,
    private val probeHost: String = "www.cloudflare.com",
    private val probePort: Int = 443,
) : AwgConfigRuntime {
    private val appContext = context.applicationContext
    @Volatile private var handshakeStartedAtSeconds = 0L
    @Volatile private var handshakeBaselineEpochSeconds = 0L

    init {
        require(probeHost.isNotBlank())
        require(probePort in 1..65535)
    }

    override fun activeConfig(): String? {
        val saved = runCatching { SavedAmneziaConfigStore.load(appContext) }.getOrNull()
            ?: return null
        // Refuse to transact if the live tunnel does not match the encrypted
        // last-known-good profile. This prevents rolling back to the wrong peer.
        return saved.text.takeIf { AmneziaWgController.isActiveConfig(it) }
    }

    override fun isTunnelUp(): Boolean = AmneziaWgController.isRunning()

    override fun replaceConfig(configText: String) {
        // Diagnostics expose handshake time only to whole-second precision. Capture
        // the previous handshake as well as the start time so a handshake that
        // happened earlier in the same second cannot verify the restarted profile.
        handshakeBaselineEpochSeconds = runCatching {
            AmneziaWgController.diagnostics(appContext).handshakeEpochSeconds
        }.getOrDefault(0L)
        handshakeStartedAtSeconds = System.currentTimeMillis() / 1000L
        AmneziaWgController.replaceConfigForTransaction(appContext, configText)
    }

    override fun awaitHandshake(timeoutMs: Long): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            val diagnostics = runCatching { AmneziaWgController.diagnostics(appContext) }.getOrNull()
            if (diagnostics?.running == true && isFreshAwgHandshake(
                    diagnostics.handshakeEpochSeconds,
                    handshakeStartedAtSeconds,
                    handshakeBaselineEpochSeconds,
                )
            ) return true
            SystemClock.sleep(250L)
        }
        return false
    }

    override fun probeThroughTunnel(): Boolean = runCatching {
        probeOnAwgNetwork()
    }.getOrElse { error ->
        KszEventLog.record(appContext, "awg_transaction_probe_failed", "WARN", mapOf(
            "reason" to error.javaClass.simpleName,
        ))
        false
    }

    override fun probeThroughTunnel(target: AwgProbeTarget): Boolean = runCatching {
        probeOnAwgNetwork(target)
    }.getOrElse { error ->
        KszEventLog.record(appContext, "awg_transaction_probe_failed", "WARN", mapOf(
            "reason" to error.javaClass.simpleName,
            "mode" to "literal_ip_tls",
        ))
        false
    }

    override fun persistActiveConfig(configText: String) {
        val displayName = runCatching { SavedAmneziaConfigStore.load(appContext)?.displayName }
            .getOrNull() ?: "Последний успешный конфиг"
        SavedAmneziaConfigStore.save(appContext, configText, displayName)
        AmneziaWgController.refreshDependentRoutesAfterVerifiedConfig(appContext, configText)
        KszEventLog.record(appContext, "awg_transaction_profile_saved")
    }

    override fun onConfigRestored(configText: String) {
        // A failure during candidate commit may happen after its encrypted save.
        // Re-establish the previous last-known-good profile before dependent routes.
        val displayName = runCatching { SavedAmneziaConfigStore.load(appContext)?.displayName }
            .getOrNull() ?: "Последний успешный конфиг"
        SavedAmneziaConfigStore.save(appContext, configText, displayName)
        AmneziaWgController.refreshDependentRoutesAfterVerifiedConfig(appContext, configText)
        KszEventLog.record(appContext, "awg_transaction_dependent_routes_restored")
    }

    @Suppress("DEPRECATION")
    private fun probeOnAwgNetwork(target: AwgProbeTarget? = null): Boolean {
        check(AmneziaWgController.isRunning()) { "AWG_TUNNEL_NOT_UP" }
        if (target != null) {
            require(target.port in 1..65535) { "AWG_PROBE_PORT_INVALID" }
            require(target.address.matches(Regex("[0-9a-fA-F:.]+"))) { "AWG_PROBE_IP_INVALID" }
            require(target.tlsServerName.matches(Regex("(?i)^(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)*$"))) {
                "AWG_PROBE_TLS_NAME_INVALID"
            }
        }
        val manager = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: error("CONNECTIVITY_MANAGER_UNAVAILABLE")
        val vpnNetworks = manager.allNetworks.mapNotNull { network ->
            val capabilities = manager.getNetworkCapabilities(network) ?: return@mapNotNull null
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            ) network to capabilities else null
        }
        val exact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            vpnNetworks.filter { (_, capabilities) ->
                val info = capabilities.transportInfo ?: return@filter false
                runCatching {
                    info.javaClass.getMethod("getSessionId").invoke(info) as? String
                }.getOrNull() == "kszawg"
            }
        } else emptyList()
        val network: Network = when {
            exact.size == 1 -> exact.single().first
            exact.size > 1 -> error("AWG_NETWORK_AMBIGUOUS")
            vpnNetworks.size == 1 -> vpnNetworks.single().first
            else -> error("AWG_NETWORK_NOT_UNIQUE")
        }
        val vpnAddresses = manager.getLinkProperties(network)?.linkAddresses.orEmpty()
            .map { it.address }.toSet()
        check(vpnAddresses.isNotEmpty()) { "AWG_INTERFACE_ADDRESS_MISSING" }
        val targetHost = target?.tlsServerName ?: probeHost
        val targetPort = target?.port ?: probePort
        val resolved = if (target == null) {
            network.getAllByName(probeHost).filter {
                (it is Inet4Address || it is Inet6Address) && !it.isLinkLocalAddress
            }.take(4)
        } else {
            listOf(java.net.InetAddress.getByName(target.address)).filter {
                (it is Inet4Address || it is Inet6Address) && !it.isLinkLocalAddress
            }
        }
        check(resolved.isNotEmpty()) { "AWG_PROBE_DNS_EMPTY" }

        for (address in resolved) {
            var raw: Socket? = null
            var tls: SSLSocket? = null
            try {
                val socket = network.socketFactory.createSocket()
                raw = socket
                socket.connect(InetSocketAddress(address, targetPort), 5_000)
                socket.soTimeout = 5_000
                check(socket.localAddress in vpnAddresses) { "AWG_PROBE_SOURCE_NOT_VPN" }
                val secure = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                    .createSocket(socket, targetHost, targetPort, true) as SSLSocket
                tls = secure
                secure.soTimeout = 5_000
                secure.sslParameters = secure.sslParameters.apply {
                    endpointIdentificationAlgorithm = "HTTPS"
                }
                secure.startHandshake()
                check(socket.localAddress in vpnAddresses) { "AWG_PROBE_SOURCE_CHANGED" }
                KszEventLog.record(appContext, "awg_transaction_probe_succeeded", details = mapOf(
                    "host" to targetHost,
                    "family" to if (address is Inet4Address) "IPV4" else "IPV6",
                    "validated" to "vpn_source_and_tls",
                ))
                return true
            } catch (_: Exception) {
                // Try another address, but never downgrade to the physical network.
            } finally {
                runCatching { tls?.close() }
                if (tls == null) runCatching { raw?.close() }
            }
        }
        error("AWG_PROBE_ALL_ADDRESSES_FAILED")
    }
}
