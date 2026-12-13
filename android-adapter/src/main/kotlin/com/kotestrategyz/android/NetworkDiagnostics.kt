package com.kotestrategyz.android

import android.net.Network
import android.os.Build
import android.os.SystemClock
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

enum class DiagnosticStage { DNS, TCP, TLS }

data class DiagnosticStep(
    val success: Boolean,
    val elapsedMillis: Long?,
    val detail: String,
)

data class NetworkHostDiagnostic(
    val host: String,
    val family: AddressFamily,
    val resolvedAddresses: List<String>,
    val dns: DiagnosticStep,
    val tcp: DiagnosticStep,
    val tls: DiagnosticStep,
    val tlsVersion: String? = null,
    val cipherSuite: String? = null,
) {
    val success: Boolean get() = dns.success && tcp.success && tls.success

    /** First failed layer; later stages are not used to relabel an earlier failure. */
    val failedStage: DiagnosticStage?
        get() = when {
            !dns.success -> DiagnosticStage.DNS
            !tcp.success -> DiagnosticStage.TCP
            !tls.success -> DiagnosticStage.TLS
            else -> null
        }
}

/**
 * Performs network-bound DNS, TCP and certificate-verified TLS checks against
 * one Android Network and one address family. This diagnoses the physical
 * network path; it does not claim that an app-specific VPN/proxy route works.
 */
object NetworkDiagnostics {
    fun probe(
        network: Network,
        host: String,
        family: AddressFamily,
        port: Int = 443,
        timeoutMillis: Int = 3500,
    ): NetworkHostDiagnostic {
        require(host.isNotBlank()) { "host must not be blank" }
        require(port in 1..65535) { "port out of range" }
        require(timeoutMillis > 0) { "timeout must be positive" }

        val dnsStart = SystemClock.elapsedRealtime()
        val resolved = try {
            network.getAllByName(host).filter { address ->
                when (family) {
                    AddressFamily.IPV4 -> address is Inet4Address
                    AddressFamily.IPV6 -> address is Inet6Address && !address.isLinkLocalAddress
                }
            }
        } catch (error: Exception) {
            val dns = DiagnosticStep(false, SystemClock.elapsedRealtime() - dnsStart, error.javaClass.simpleName)
            return failed(host, family, emptyList(), dns, "DNS_NOT_AVAILABLE")
        }
        val dnsElapsed = SystemClock.elapsedRealtime() - dnsStart
        if (resolved.isEmpty()) {
            val dns = DiagnosticStep(false, dnsElapsed, "NO_ADDRESS_FOR_FAMILY")
            return failed(host, family, emptyList(), dns, "DNS_EMPTY")
        }
        val addresses = resolved.mapNotNull { it.hostAddress }
        if (addresses.isEmpty()) {
            val dns = DiagnosticStep(false, dnsElapsed, "NO_ADDRESS_TEXT")
            return failed(host, family, emptyList(), dns, "DNS_EMPTY")
        }
        val dns = DiagnosticStep(true, dnsElapsed, "RESOLVED_${resolved.size}")

        var lastTcpError = "CONNECT_FAILED"
        val tcpStart = SystemClock.elapsedRealtime()
        for (address in resolved) {
            val raw = network.socketFactory.createSocket()
            try {
                raw.connect(InetSocketAddress(address, port), timeoutMillis)
                val tcpElapsed = SystemClock.elapsedRealtime() - tcpStart
                val tcp = DiagnosticStep(true, tcpElapsed, "CONNECTED")
                return runTls(raw, host, port, family, addresses, dns, tcp, timeoutMillis)
            } catch (error: Exception) {
                lastTcpError = error.javaClass.simpleName
            } finally {
                if (!raw.isClosed) runCatching { raw.close() }
            }
        }
        return failed(
            host, family, addresses, dns,
            "TCP_$lastTcpError",
            tcp = DiagnosticStep(false, SystemClock.elapsedRealtime() - tcpStart, lastTcpError),
        )
    }

    private fun runTls(
        raw: Socket,
        host: String,
        port: Int,
        family: AddressFamily,
        addresses: List<String>,
        dns: DiagnosticStep,
        tcp: DiagnosticStep,
        timeoutMillis: Int,
    ): NetworkHostDiagnostic {
        val start = SystemClock.elapsedRealtime()
        var tlsSocket: SSLSocket? = null
        try {
            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            tlsSocket = factory.createSocket(raw, host, port, true) as SSLSocket
            tlsSocket.soTimeout = timeoutMillis
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                tlsSocket.sslParameters = tlsSocket.sslParameters.apply {
                    endpointIdentificationAlgorithm = "HTTPS"
                }
            }
            tlsSocket.startHandshake()
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N &&
                !HttpsURLConnection.getDefaultHostnameVerifier().verify(host, tlsSocket.session)
            ) {
                throw javax.net.ssl.SSLPeerUnverifiedException("TLS_HOSTNAME_MISMATCH")
            }
            val elapsed = SystemClock.elapsedRealtime() - start
            val tls = DiagnosticStep(true, elapsed, "CERTIFICATE_AND_HOSTNAME_VALID")
            return NetworkHostDiagnostic(
                host, family, addresses, dns, tcp, tls,
                tlsSocket.session.protocol, tlsSocket.session.cipherSuite,
            )
        } catch (error: Exception) {
            val tls = DiagnosticStep(false, SystemClock.elapsedRealtime() - start, error.javaClass.simpleName)
            return NetworkHostDiagnostic(host, family, addresses, dns, tcp, tls)
        } finally {
            runCatching { tlsSocket?.close() }
            if (tlsSocket == null) runCatching { raw.close() }
        }
    }

    private fun failed(
        host: String,
        family: AddressFamily,
        addresses: List<String>,
        dns: DiagnosticStep,
        detail: String,
        tcp: DiagnosticStep = DiagnosticStep(false, null, detail),
    ) = NetworkHostDiagnostic(
        host = host,
        family = family,
        resolvedAddresses = addresses,
        dns = dns,
        tcp = tcp,
        tls = DiagnosticStep(false, null, "NOT_REACHED"),
    )
}
