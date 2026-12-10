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

/** Four isolated TLS handshakes; each result must use an AWG VPN source address. */
object TelegramTlsMatrixProbe {
    private const val HOST = "kws2.web.telegram.org"
    private const val PORT = 443
    private const val TIMEOUT_MS = 5_000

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
        val addresses = network.getAllByName(HOST).filterIsInstance<Inet4Address>()
        if (addresses.isEmpty()) throw IOException("AWG_DNS_NO_IPV4")
        val address = addresses.first()

        val cases = listOf(
            ProbeCase(bindToVpn = false, tls12Only = false),
            ProbeCase(bindToVpn = false, tls12Only = true),
            ProbeCase(bindToVpn = true, tls12Only = false),
            ProbeCase(bindToVpn = true, tls12Only = true),
        )
        return cases.map { runOne(context, network, vpnIpv4, address, it) }
    }

    private data class ProbeCase(val bindToVpn: Boolean, val tls12Only: Boolean)

    private fun remainingTimeout(started: Long): Int {
        val remaining = TIMEOUT_MS - (SystemClock.elapsedRealtime() - started).toInt()
        if (remaining <= 0) throw SocketTimeoutException("TLS_MATRIX_DEADLINE_EXCEEDED")
        return remaining
    }

    private fun runOne(
        context: Context,
        network: Network,
        vpnIpv4: Set<Inet4Address>,
        address: Inet4Address,
        probeCase: ProbeCase,
    ): String {
        val started = SystemClock.elapsedRealtime()
        var raw: Socket? = null
        var tls: SSLSocket? = null
        var stage = "socket"
        val bindLabel = if (probeCase.bindToVpn) "да" else "нет"
        val profile = if (probeCase.tls12Only) "TLS1.2" else "default"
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
                .createSocket(socket, HOST, PORT, true) as SSLSocket
            tls = secureSocket
            if (probeCase.tls12Only) secureSocket.enabledProtocols = arrayOf("TLSv1.2")
            secureSocket.soTimeout = remainingTimeout(started)
            secureSocket.startHandshake()
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(HOST, secureSocket.session)) {
                throw IOException("TLS_HOSTNAME_VERIFY_FAILED")
            }
            val elapsed = SystemClock.elapsedRealtime() - started
            KszEventLog.record(context, "mtproto_tls_matrix_result", details = mapOf(
                "bind_vpn" to bindLabel, "tls_profile" to profile,
                "result" to "OK", "duration_ms" to elapsed.toString(), "stage" to "tls_ready",
            ))
            "$bindLabel | $profile | OK | ${elapsed} мс | ${secureSocket.session.protocol}"
        } catch (error: Exception) {
            val elapsed = SystemClock.elapsedRealtime() - started
            val reason = error.javaClass.simpleName + (error.message?.let { ":$it" } ?: "")
            KszEventLog.record(context, "mtproto_tls_matrix_result", "WARN", mapOf(
                "bind_vpn" to bindLabel, "tls_profile" to profile,
                "result" to "FAIL", "reason" to error.javaClass.simpleName,
                "duration_ms" to elapsed.toString(), "stage" to stage,
            ))
            "$bindLabel | $profile | FAIL | ${elapsed} мс | $reason"
        } finally {
            runCatching { tls?.close() }
            if (tls == null) runCatching { raw?.close() }
        }
    }
}
