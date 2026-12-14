package com.kotestrategyz.android

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.util.Base64
import com.kotestrategyz.core.WebSocketFrameCodec
import com.kotestrategyz.core.WebSocketUpgradeRequest
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import java.util.concurrent.ConcurrentHashMap

/**
 * TLS WebSocket connector for the Telegram MTProto relay.
 * The caller supplies a socket-preparation policy. In ByeDPI mode it bypasses
 * KSZ's TUN; in AmneziaWG mode it deliberately leaves sockets unprotected so
 * Android routes them through the active AWG tunnel.
 */
internal object MtProtoWsFailureCache {
    private const val TTL_MS = 10 * 60 * 1000L
    // A DNS/WSS sweep can discover many host/IP pairs. Keep this volatile
    // negative cache bounded so transient outages cannot grow it indefinitely.
    const val MAX_ENTRIES = 128
    private val lock = Any()
    private val failedUntil = java.util.LinkedHashMap<String, Long>(16, 0.75f, true)

    fun isFailed(context: Context?, address: String): Boolean =
        isFailed(context, "", address)

    fun isFailed(context: Context?, host: String, address: String): Boolean {
        val cacheKey = key(context, host, address)
        val now = android.os.SystemClock.elapsedRealtime()
        synchronized(lock) {
            pruneExpired(now)
            val until = failedUntil[cacheKey] ?: return false
            if (until <= now) {
                failedUntil.remove(cacheKey)
                return false
            }
            return true
        }
    }

    // Compatibility for non-WSS legacy probes; new WSS paths use host+IP and
    // only cache the two explicitly classified failures below.
    @Deprecated("Only stage-classified host/IP failures may enter the negative cache")
    fun markFailed(context: Context?, address: String) {
        // Unclassified failures are intentionally not cached.
    }

    fun markFailed(context: Context?, host: String, address: String, error: Throwable) {
        val hostnameFailure = error is SSLException &&
            error.message.orEmpty().contains("hostname verification", ignoreCase = true)
        val tcpTimeout = error is SocketTimeoutException
        if (address.isBlank() || !(hostnameFailure || tcpTimeout)) return
        val now = android.os.SystemClock.elapsedRealtime()
        synchronized(lock) {
            pruneExpired(now)
            failedUntil[key(context, host, address)] = now + TTL_MS
            while (failedUntil.size > MAX_ENTRIES) {
                val eldest = failedUntil.entries.iterator()
                if (!eldest.hasNext()) break
                eldest.next()
                eldest.remove()
            }
        }
    }

    fun clearAll() {
        synchronized(lock) { failedUntil.clear() }
    }

    fun remainingMillis(context: Context?, address: String): Long =
        remainingMillis(context, "", address)

    fun remainingMillis(context: Context?, host: String, address: String): Long {
        val cacheKey = key(context, host, address)
        val now = android.os.SystemClock.elapsedRealtime()
        synchronized(lock) {
            pruneExpired(now)
            val until = failedUntil[cacheKey] ?: return 0L
            val remaining = until - now
            if (remaining <= 0L) failedUntil.remove(cacheKey)
            return remaining.coerceAtLeast(0L)
        }
    }

    internal fun entryCount(): Int = synchronized(lock) {
        pruneExpired(android.os.SystemClock.elapsedRealtime())
        failedUntil.size
    }

    private fun pruneExpired(now: Long) {
        val iterator = failedUntil.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value <= now) iterator.remove()
        }
    }

    private fun key(context: Context?, host: String, address: String): String =
        "${networkKey(context)}|${host.lowercase(java.util.Locale.US)}|$address|443"

    private fun networkKey(context: Context?): String {
        val manager = context?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val active = runCatching { manager?.activeNetwork }.getOrNull()
            ?: return "network-unknown"
        val capabilities = runCatching { manager?.getNetworkCapabilities(active) }.getOrNull()
        if (capabilities?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true) {
            val physical = runCatching {
                manager?.allNetworks.orEmpty().filter { network ->
                    val caps = manager?.getNetworkCapabilities(network)
                    caps != null &&
                        !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) &&
                        caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                }.map { it.networkHandle }.sorted()
            }.getOrDefault(emptyList())
            if (physical.isNotEmpty()) return "underlay-${physical.joinToString("-")}"
        }
        return "network-${active.networkHandle}"
    }
}

class MtProtoTlsWebSocketConnector(
    private val prepareSocket: (Socket) -> Boolean,
    private val connectTimeoutMillis: Int = 10_000,
    private val maxHandshakeHeaderBytes: Int = 16 * 1024,
    private val eventContext: Context? = null,
    private val verifyConnected: ((Socket) -> Boolean)? = null,
    private val resolveHost: (String) -> Array<InetAddress> = { InetAddress.getAllByName(it) },
    private val tlsHandshakeTimeoutMillis: Int = 3_000,
    private val useNegativeCache: Boolean = true,
) {
    fun connect(
        host: String,
        path: String = "/apiws",
        connectAddress: String = host,
    ): MtProtoWebSocketConnection {
        require(host.isNotBlank() && !host.contains('/') && !host.contains(':'))
        require(connectAddress.isNotBlank() && !connectAddress.contains('/') && !connectAddress.contains(':'))
        require(path.startsWith("/") && path.none { it == '\r' || it == '\n' })
        record("mtproto_ws_connect_started", details = mapOf("endpoint" to host))

        // Resolve once, but run the complete TCP -> TLS -> HTTP Upgrade chain
        // independently for every IPv4 address. A TCP-connected socket is not
        // reusable after a TLS abort (notably during Android network handover).
        val ipv4 = try {
            resolveHost(connectAddress).filterIsInstance<Inet4Address>()
        } catch (error: Exception) {
            record("mtproto_ws_dns_failed", "WARN", mapOf("endpoint" to host, "reason" to error.javaClass.simpleName))
            throw IOException("MTPROTO_WS_IPV4_DNS_FAILED", error)
        }
        if (ipv4.isEmpty()) throw IOException("MTPROTO_WS_NO_IPV4_ADDRESS")
        record("mtproto_ws_dns_resolved", details = mapOf(
            "endpoint" to host,
            "ipv4_count" to ipv4.size.toString(),
            "ipv6_ignored" to "true",
        ))

        var lastError: Exception? = null
        for (address in ipv4.distinctBy { it.hostAddress }) {
            val addressText = address.hostAddress.orEmpty()
            if (useNegativeCache && MtProtoWsFailureCache.isFailed(eventContext, host, addressText)) {
                record("mtproto_ws_candidate_skipped_negative_cache", "WARN", mapOf(
                    "endpoint" to host, "address" to addressText,
                    "retry_in_ms" to MtProtoWsFailureCache.remainingMillis(eventContext, host, addressText).toString(),
                ))
                continue
            }
            val candidate = Socket()
            val attemptStarted = android.os.SystemClock.elapsedRealtime()
            val deadline = attemptStarted + connectTimeoutMillis.toLong()
            var failureStage = "socket_prepare"
            try {
                // Re-run this for every address: in AWG mode the callback must
                // bind to the currently active VPN Network, not a stale socket.
                if (!prepareSocket(candidate)) throw IOException("VPN_SOCKET_ROUTE_BIND_FAILED")
                candidate.tcpNoDelay = true
                record("mtproto_ws_ipv4_attempt", details = mapOf(
                    "endpoint" to host,
                    "address" to address.hostAddress.orEmpty(),
                ))

                failureStage = "tcp_connect"
                candidate.connect(InetSocketAddress(address, 443), remainingTimeout(deadline))
                if (verifyConnected != null && !verifyConnected.invoke(candidate)) {
                    throw IOException("VPN_SOCKET_LEAK_BLOCKED")
                }
                candidate.soTimeout = remainingTimeout(deadline)
                record("mtproto_ws_tcp_connected", details = mapOf(
                    "endpoint" to host,
                    "address" to address.hostAddress.orEmpty(),
                    "stage" to "tcp_connected",
                ))

                failureStage = "tls_handshake"
                val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                    .createSocket(candidate, host, 443, true) as SSLSocket
                val tlsTimeoutMillis = minOf(tlsHandshakeTimeoutMillis, remainingTimeout(deadline))
                tls.soTimeout = tlsTimeoutMillis
                configureSni(tls, host)
                record("mtproto_ws_tls_client_hello_started", details = mapOf(
                    "endpoint" to host,
                    "address" to address.hostAddress.orEmpty(),
                    "sni" to host,
                    "timeout_ms" to tlsTimeoutMillis.toString(),
                ))
                try {
                    tls.startHandshake()
                } catch (error: Exception) {
                    record("mtproto_ws_tls_handshake_failed", "WARN", mapOf(
                        "endpoint" to host,
                        "address" to address.hostAddress.orEmpty(),
                        "sni" to host,
                        "stage" to "tls_handshake",
                        "reason" to error.javaClass.simpleName,
                        "elapsed_ms" to (android.os.SystemClock.elapsedRealtime() - attemptStarted).toString(),
                    ))
                    throw error
                }
                if (verifyConnected != null && !verifyConnected.invoke(tls)) {
                    throw IOException("VPN_SOCKET_ROUTE_CHANGED_DURING_TLS")
                }
                if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, tls.session)) {
                    throw SSLException("WebSocket TLS hostname verification failed")
                }
                record("mtproto_ws_tls_ready", details = mapOf(
                    "endpoint" to host,
                    "address" to address.hostAddress.orEmpty(),
                    "stage" to "tls_handshake",
                    "elapsed_ms" to (android.os.SystemClock.elapsedRealtime() - attemptStarted).toString(),
                    "tls_protocol" to tls.session.protocol,
                    "sni" to host,
                ))

                failureStage = "websocket_upgrade"
                tls.soTimeout = remainingTimeout(deadline)
                val nonce = ByteArray(16).also { SecureRandom().nextBytes(it) }
                val key = Base64.encodeToString(nonce, Base64.NO_WRAP)
                val request = WebSocketUpgradeRequest.buildUpgradeRequest(path, host, key)
                tls.outputStream.write(request.toByteArray(Charsets.US_ASCII))
                tls.outputStream.flush()

                val headers = readUpgradeHeaders(tls, maxHandshakeHeaderBytes)
                record("mtproto_ws_upgrade_response_received", details = mapOf(
                    "endpoint" to host,
                    "address" to address.hostAddress.orEmpty(),
                    "http_status" to (headers["__status"] ?: "missing"),
                    "stage" to "websocket_upgrade",
                ))
                val accept = headers["sec-websocket-accept"]
                val expected = Base64.encodeToString(
                    MessageDigest.getInstance("SHA-1")
                        .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(Charsets.US_ASCII)),
                    Base64.NO_WRAP,
                )
                if (headers["__status"] != "101" ||
                    !headers["upgrade"].equals("websocket", ignoreCase = true) ||
                    headers["connection"].orEmpty().split(',').none { it.trim().equals("upgrade", ignoreCase = true) } ||
                    accept != expected
                ) {
                    throw IOException("Invalid WebSocket upgrade response: ${headers["__status"]}")
                }
                val protocol = headers["sec-websocket-protocol"]
                if (protocol != null && protocol != "binary") throw IOException("Unexpected WebSocket subprotocol")
                if (headers.containsKey("sec-websocket-extensions")) throw IOException("Unexpected WebSocket extension")
                tls.soTimeout = 0
                record("mtproto_ws_upgrade_succeeded", details = mapOf(
                    "endpoint" to host,
                    "address" to address.hostAddress.orEmpty(),
                    "stage" to "websocket_upgrade",
                    "elapsed_ms" to (android.os.SystemClock.elapsedRealtime() - attemptStarted).toString(),
                ))
                return MtProtoWebSocketConnection(tls) { close ->
                    record("mtproto_ws_close_received", "WARN", mapOf(
                        "code" to (close.code?.toString() ?: "none"),
                        "reason" to close.reason,
                        "after_bytes" to close.afterBytes.toString(),
                    ))
                }
            } catch (error: Exception) {
                lastError = error
                val cacheTcpTimeout = failureStage == "tcp_connect" && error is SocketTimeoutException
                val cacheHostnameFailure = failureStage == "tls_handshake" &&
                    error is SSLException && error.message.orEmpty().contains("hostname verification", ignoreCase = true)
                if (useNegativeCache && (cacheTcpTimeout || cacheHostnameFailure)) {
                    MtProtoWsFailureCache.markFailed(eventContext, host, addressText, error)
                }
                record("mtproto_ws_connect_failed", "WARN", mapOf(
                    "endpoint" to host,
                    "address" to address.hostAddress.orEmpty(),
                    "stage" to failureStage,
                    "reason" to error.javaClass.simpleName,
                    "elapsed_ms" to (android.os.SystemClock.elapsedRealtime() - attemptStarted).toString(),
                    "detail" to (error.message ?: "no_message").take(120),
                ))
                runCatching { candidate.close() }
            }
        }
        throw IOException("MTPROTO_WEBSOCKET_ROUTE_FAILED", lastError)
    }

    private fun remainingTimeout(deadline: Long): Int {
        val remaining = deadline - android.os.SystemClock.elapsedRealtime()
        if (remaining <= 0L) throw SocketTimeoutException("MTPROTO_WS_TOTAL_DEADLINE_EXCEEDED")
        return remaining.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    private fun record(event: String, level: String = "INFO", details: Map<String, String> = emptyMap()) {
        eventContext?.let { KszEventLog.record(it, event, level, details) }
    }

    private fun configureSni(socket: SSLSocket, host: String) {
        if (Build.VERSION.SDK_INT >= 24) {
            runCatching {
                val sniType = Class.forName("javax.net.ssl.SNIHostName")
                val sni = sniType.getConstructor(String::class.java).newInstance(host)
                val parameters: SSLParameters = socket.sslParameters
                parameters.javaClass.getMethod("setServerNames", List::class.java)
                    .invoke(parameters, listOf(sni))
                socket.sslParameters = parameters
            }
        }
    }

    private fun readUpgradeHeaders(socket: SSLSocket, maxBytes: Int): Map<String, String> {
        val input = socket.inputStream
        var consumed = 0
        fun readLine(): String {
            val line = ByteArrayOutputStream()
            while (true) {
                val next = input.read()
                if (next < 0) throw IOException("Unexpected EOF during WebSocket upgrade")
                consumed++
                if (consumed > maxBytes) throw IOException("WebSocket upgrade headers too large")
                if (next == 10) break
                if (next != 13) line.write(next)
            }
            return line.toString("US-ASCII")
        }

        val status = readLine().split(' ', limit = 3)
        if (status.size < 2) throw IOException("Malformed WebSocket status line")
        val headers = LinkedHashMap<String, String>()
        while (true) {
            val line = readLine()
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon <= 0) throw IOException("Malformed WebSocket response header")
            val name = line.substring(0, colon).trim().lowercase(java.util.Locale.US)
            val value = line.substring(colon + 1).trim()
            headers[name] = if (headers.containsKey(name)) "${headers[name]}, $value" else value
        }
        headers["__status"] = status[1]
        return headers
    }
}

class MtProtoWebSocketConnection internal constructor(
    private val socket: SSLSocket,
    private val onClose: ((com.kotestrategyz.core.WebSocketCloseFrame) -> Unit)? = null,
) : AutoCloseable {
    private val codec = WebSocketFrameCodec()
    private val writeLock = Any()
    private val output = object : OutputStream() {
        override fun write(value: Int) = synchronized(writeLock) { socket.outputStream.write(value) }
        override fun write(buffer: ByteArray, offset: Int, length: Int) =
            synchronized(writeLock) { socket.outputStream.write(buffer, offset, length) }
        override fun flush() = synchronized(writeLock) { socket.outputStream.flush() }
    }

    fun sendBinary(payload: ByteArray) {
        synchronized(writeLock) {
            socket.outputStream.write(codec.encodeClientBinary(payload))
            socket.outputStream.flush()
        }
    }

    fun setReadTimeout(timeoutMillis: Int) {
        require(timeoutMillis >= 0)
        socket.soTimeout = timeoutMillis
    }

    fun receiveMessage(): ByteArray? {
        val message = codec.readMessage(socket.inputStream, output)
        if (message == null) codec.lastCloseFrame?.let { close -> onClose?.invoke(close) }
        return message
    }

    override fun close() {
        runCatching {
            synchronized(writeLock) {
                socket.outputStream.write(codec.encodeClientClose())
                socket.outputStream.flush()
            }
        }
        runCatching { socket.close() }
    }
}
