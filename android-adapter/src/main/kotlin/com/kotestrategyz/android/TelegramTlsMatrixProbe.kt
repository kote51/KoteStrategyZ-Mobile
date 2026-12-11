package com.kotestrategyz.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Isolated TLS diagnostics. Every connection is required to use an AWG VPN
 * source address, including the unbound/default-routing cases.
 */
object TelegramTlsMatrixProbe {
    private const val PRIMARY_HOST = "kws2.web.telegram.org"
    private const val CONTROL_HOST = "www.cloudflare.com"
    private const val PORT = 443
    private const val TIMEOUT_MS = 5_000

    private val alternateTelegramHosts = listOf(
        "kws1.web.telegram.org",
        "kws3.web.telegram.org",
        "kws4.web.telegram.org",
        "kws5.web.telegram.org",
        "kws2-1.web.telegram.org",
        "zws2.web.telegram.org",
        "venus.web.telegram.org",
    )

    private val matrixCases = listOf(
        ProbeCase(bindToVpn = false, tls12Only = false),
        ProbeCase(bindToVpn = false, tls12Only = true),
        ProbeCase(bindToVpn = true, tls12Only = false),
        ProbeCase(bindToVpn = true, tls12Only = true),
    )

    fun run(context: Context): List<String> {
        require(AmneziaWgController.isTunnelUp()) { "AWG_TUNNEL_NOT_UP" }
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: throw IOException("CONNECTIVITY_MANAGER_UNAVAILABLE")
        @Suppress("DEPRECATION")
        val vpnNetworks = manager.allNetworks.mapNotNull { network ->
            val caps = manager.getNetworkCapabilities(network) ?: return@mapNotNull null
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) network to caps else null
        }
        val exactMatches = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            vpnNetworks.filter { (_, caps) ->
                val info = caps.transportInfo ?: return@filter false
                runCatching { info.javaClass.getMethod("getSessionId").invoke(info) as? String }
                    .getOrNull() == "kszawg"
            }
        } else emptyList()
        val network = when {
            exactMatches.size == 1 -> exactMatches.single().first
            exactMatches.size > 1 -> throw IOException("AMBIGUOUS_AWG_NETWORK")
            vpnNetworks.size == 1 -> vpnNetworks.single().first
            else -> throw IOException("AWG_VPN_NETWORK_NOT_UNIQUE")
        }
        val vpnIpv4 = manager.getLinkProperties(network)?.linkAddresses.orEmpty()
            .map { it.address }.filterIsInstance<Inet4Address>().toSet()
        if (vpnIpv4.isEmpty()) throw IOException("AWG_VPN_IPV4_UNAVAILABLE")

        val results = mutableListOf<String>()
        // Keep the original four-cell matrix on the primary Telegram hostname.
        results += runTarget(context, network, vpnIpv4, PRIMARY_HOST, "telegram", matrixCases)
        // The control uses exactly the same four cases and code path.
        results += runTarget(context, network, vpnIpv4, CONTROL_HOST, "control", matrixCases)
        // Probe alternate Telegram frontends with the baseline unbound/default-TLS case.
        alternateTelegramHosts.forEach { host ->
            results += runTarget(
                context, network, vpnIpv4, host, "telegram_alt",
                listOf(ProbeCase(bindToVpn = false, tls12Only = false)),
            )
        }
        return results
    }

    private data class ProbeCase(val bindToVpn: Boolean, val tls12Only: Boolean)

    private fun runTarget(
        context: Context,
        network: Network,
        vpnIpv4: Set<Inet4Address>,
        host: String,
        kind: String,
        cases: List<ProbeCase>,
    ): List<String> {
        val addresses = runCatching { network.getAllByName(host).filterIsInstance<Inet4Address>() }
            .getOrElse { error ->
                cases.forEach { probeCase ->
                    recordFailure(
                        context, kind, host, "unresolved", probeCase, "dns",
                        error.javaClass.simpleName,
                    )
                }
                return listOf("$kind | $host | DNS FAIL | ${error.javaClass.simpleName}")
            }
        if (addresses.isEmpty()) {
            cases.forEach { probeCase ->
                recordFailure(context, kind, host, "unresolved", probeCase, "dns", "AWG_DNS_NO_IPV4")
            }
            return listOf("$kind | $host | DNS FAIL | no IPv4")
        }
        // Try every resolved IPv4 address, not just the first DNS answer.
        val tlsResults = addresses.flatMap { address ->
            cases.map { probeCase ->
                runOne(context, network, vpnIpv4, host, address, kind, probeCase)
            }
        }
        // TLS readiness does not prove that Telegram accepts a WebSocket route.
        // Run the real HTTP 101 upgrade on the same AWG-scoped DNS/socket path.
        val upgradeResults = if (kind.startsWith("telegram")) {
            listOf(runWebSocketUpgradeProbe(context, network, vpnIpv4, host))
        } else emptyList()
        return tlsResults + upgradeResults
    }

    private fun runWebSocketUpgradeProbe(
        context: Context,
        network: Network,
        vpnIpv4: Set<Inet4Address>,
        host: String,
    ): String {
        val started = SystemClock.elapsedRealtime()
        var connection: MtProtoWebSocketConnection? = null
        return try {
            val connector = MtProtoTlsWebSocketConnector(
                prepareSocket = { socket ->
                    network.bindSocket(socket)
                    true
                },
                connectTimeoutMillis = TIMEOUT_MS,
                eventContext = context,
                verifyConnected = { socket ->
                    (socket.localAddress as? Inet4Address)?.let { it in vpnIpv4 } == true
                },
                resolveHost = { name -> network.getAllByName(name) },
            )
            connection = connector.connect(host)
            val elapsed = SystemClock.elapsedRealtime() - started
            KszEventLog.record(context, "mtproto_ws_upgrade_matrix_result", details = mapOf(
                "kind" to "telegram",
                "host" to host,
                "result" to "OK",
                "stage" to "websocket_upgrade",
                "duration_ms" to elapsed.toString(),
                "validated" to "http_101",
            ))
            "$host | WebSocket Upgrade OK | ${elapsed} мс"
        } catch (error: Exception) {
            val elapsed = SystemClock.elapsedRealtime() - started
            KszEventLog.record(context, "mtproto_ws_upgrade_matrix_result", "WARN", mapOf(
                "kind" to "telegram",
                "host" to host,
                "result" to "FAIL",
                "stage" to "websocket_upgrade",
                "duration_ms" to elapsed.toString(),
                "reason" to error.javaClass.simpleName,
            ))
            "$host | WebSocket Upgrade FAIL | ${error.javaClass.simpleName} | ${elapsed} мс"
        } finally {
            runCatching { connection?.close() }
        }
    }

    private fun remainingTimeout(started: Long): Int {
        val remaining = TIMEOUT_MS - (SystemClock.elapsedRealtime() - started).toInt()
        if (remaining <= 0) throw SocketTimeoutException("TLS_MATRIX_DEADLINE_EXCEEDED")
        return remaining
    }

    private fun runOne(
        context: Context,
        network: Network,
        vpnIpv4: Set<Inet4Address>,
        host: String,
        address: Inet4Address,
        kind: String,
        probeCase: ProbeCase,
    ): String {
        val started = SystemClock.elapsedRealtime()
        var raw: Socket? = null
        var tls: SSLSocket? = null
        var stage = "socket"
        val bindLabel = if (probeCase.bindToVpn) "yes" else "no"
        val profile = if (probeCase.tls12Only) "TLS1.2" else "default"
        val addressText = address.hostAddress ?: "unknown"
        return try {
            val socket = Socket()
            raw = socket
            if (probeCase.bindToVpn) {
                stage = "bind"
                network.bindSocket(socket)
            }
            stage = "tcp_connect"
            socket.connect(InetSocketAddress(address, PORT), TIMEOUT_MS)
            socket.soTimeout = remainingTimeout(started)
            stage = "source_verify"
            val source = socket.localAddress as? Inet4Address ?: throw IOException("SOURCE_NOT_IPV4")
            if (source !in vpnIpv4) throw IOException("SOURCE_NOT_AWG_VPN")
            stage = "tls_handshake"
            val secureSocket = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                .createSocket(socket, host, PORT, true) as SSLSocket
            tls = secureSocket
            if (probeCase.tls12Only) secureSocket.enabledProtocols = arrayOf("TLSv1.2")
            secureSocket.soTimeout = remainingTimeout(started)
            secureSocket.startHandshake()
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, secureSocket.session)) {
                throw IOException("TLS_HOSTNAME_VERIFY_FAILED")
            }
            val elapsed = SystemClock.elapsedRealtime() - started
            KszEventLog.record(context, "mtproto_tls_matrix_result", details = mapOf(
                "kind" to kind, "host" to host, "address" to addressText,
                "bind_vpn" to bindLabel, "tls_profile" to profile,
                "result" to "OK", "duration_ms" to elapsed.toString(), "stage" to "tls_ready",
            ))
            "$kind | $host ($addressText) | bind=$bindLabel | $profile | OK | ${elapsed} мс | ${secureSocket.session.protocol}"
        } catch (error: Exception) {
            val elapsed = SystemClock.elapsedRealtime() - started
            val reason = error.javaClass.simpleName + (error.message?.let { ":$it" } ?: "")
            KszEventLog.record(context, "mtproto_tls_matrix_result", "WARN", mapOf(
                "kind" to kind, "host" to host, "address" to addressText,
                "bind_vpn" to bindLabel, "tls_profile" to profile,
                "result" to "FAIL", "reason" to error.javaClass.simpleName,
                "duration_ms" to elapsed.toString(), "stage" to stage,
            ))
            "$kind | $host ($addressText) | bind=$bindLabel | $profile | FAIL | ${elapsed} мс | $reason"
        } finally {
            runCatching { tls?.close() }
            if (tls == null) runCatching { raw?.close() }
        }
    }

    private fun recordFailure(
        context: Context,
        kind: String,
        host: String,
        address: String,
        probeCase: ProbeCase,
        stage: String,
        reason: String,
    ) {
        KszEventLog.record(context, "mtproto_tls_matrix_result", "WARN", mapOf(
            "kind" to kind, "host" to host, "address" to address,
            "bind_vpn" to if (probeCase.bindToVpn) "yes" else "no",
            "tls_profile" to if (probeCase.tls12Only) "TLS1.2" else "default",
            "result" to "FAIL", "reason" to reason, "duration_ms" to "0", "stage" to stage,
        ))
    }
}
