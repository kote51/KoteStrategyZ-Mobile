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
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLException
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
    private const val FAILURE_WINDOW_MS = 60_000L
    private const val BLOCK_MS = 25_000L
    private const val RECOVERY_PROBE_INTERVAL_MS = 10_000L
    private const val WSS_FAILURE_THRESHOLD = 3
    // The cache is process-local, LRU-bounded, and scoped to the real underlay.
    const val MAX_ENTRIES = 128

    private data class FailureRecord(
        var failures: Int,
        var windowStartedAtMs: Long,
        var lastFailureAtMs: Long,
        var blockedUntilMs: Long,
        var lastReason: String,
        var nextProbeAtMs: Long = 0L,
    )

    private val lock = Any()
    private val failures = java.util.LinkedHashMap<String, FailureRecord>(16, 0.75f, true)

    fun isFailed(context: Context?, address: String): Boolean =
        isFailed(context, 0, "", address)

    fun isFailed(context: Context?, host: String, address: String): Boolean =
        isFailed(context, 0, host, address)

    fun isFailed(context: Context?, dcId: Int, host: String, address: String, stage: String = "tcp_connect", networkHandle: Long? = null): Boolean {
        val cacheKey = key(context, dcId, host, address, stage, networkHandle)
        val now = android.os.SystemClock.elapsedRealtime()
        synchronized(lock) {
            pruneExpired(now)
            val record = failures[cacheKey] ?: return false
            if (record.blockedUntilMs <= now) return false
            if (record.nextProbeAtMs <= now) {
                record.nextProbeAtMs = now + RECOVERY_PROBE_INTERVAL_MS
                return false
            }
            return true
        }
    }

    @Deprecated("Only stage-classified host/IP failures may enter the negative cache")
    fun markFailed(context: Context?, address: String) {
        // Unclassified legacy failures are intentionally not cached.
    }

    fun markFailed(context: Context?, host: String, address: String, error: Throwable) {
        markFailed(context, 0, host, address, "unknown", error)
    }

    fun markFailed(
        context: Context?,
        dcId: Int,
        host: String,
        address: String,
        stage: String,
        error: Throwable,
        networkHandle: Long? = null,
    ) {
        // Negative cache is only evidence about a concrete remote address after
        // a real TCP connect timeout. TLS, hostname, protocol and local-route
        // failures must never poison the address.
        val classifiedTcpTimeout = error is SocketTimeoutException && stage == "tcp_connect"
        if (address.isBlank() || !classifiedTcpTimeout) return

        val now = android.os.SystemClock.elapsedRealtime()
        val cacheKey = key(context, dcId, host, address, stage, networkHandle)
        synchronized(lock) {
            pruneExpired(now)
            val current = failures[cacheKey]
            val record = if (current == null || now - current.windowStartedAtMs > FAILURE_WINDOW_MS) {
                FailureRecord(1, now, now, 0L, failureReason(stage, error))
            } else {
                current.failures += 1
                current.lastFailureAtMs = now
                current.lastReason = failureReason(stage, error)
                current
            }
            if (record.failures >= WSS_FAILURE_THRESHOLD) {
                record.blockedUntilMs = now + BLOCK_MS
                record.nextProbeAtMs = now + RECOVERY_PROBE_INTERVAL_MS
            }
            failures[cacheKey] = record
            while (failures.size > MAX_ENTRIES) {
                val eldest = failures.entries.iterator()
                if (!eldest.hasNext()) break
                eldest.next()
                eldest.remove()
            }
        }
    }

    /** A completed TLS + HTTP 101 connection proves this WSS endpoint is alive. */
    fun markSucceeded(context: Context?, dcId: Int, host: String, address: String, networkHandle: Long? = null) {
        val prefix = keyPrefix(context, dcId, host, address, networkHandle)
        synchronized(lock) {
            val iterator = failures.keys.iterator()
            while (iterator.hasNext()) if (iterator.next().startsWith(prefix)) iterator.remove()
        }
    }

    fun clearAll() {
        synchronized(lock) { failures.clear() }
    }

    fun remainingMillis(context: Context?, address: String): Long =
        remainingMillis(context, 0, "", address)

    fun remainingMillis(context: Context?, host: String, address: String): Long =
        remainingMillis(context, 0, host, address)

    fun remainingMillis(context: Context?, dcId: Int, host: String, address: String, stage: String = "tcp_connect", networkHandle: Long? = null): Long {
        val cacheKey = key(context, dcId, host, address, stage, networkHandle)
        val now = android.os.SystemClock.elapsedRealtime()
        synchronized(lock) {
            pruneExpired(now)
            return ((failures[cacheKey]?.blockedUntilMs ?: 0L) - now).coerceAtLeast(0L)
        }
    }

    internal fun entryCount(): Int = synchronized(lock) {
        pruneExpired(android.os.SystemClock.elapsedRealtime())
        failures.size
    }

    private fun pruneExpired(now: Long) {
        val iterator = failures.entries.iterator()
        while (iterator.hasNext()) {
            val record = iterator.next().value
            val blockExpired = record.blockedUntilMs > 0L && record.blockedUntilMs <= now
            val failureWindowExpired = record.blockedUntilMs == 0L &&
                now - record.lastFailureAtMs > FAILURE_WINDOW_MS
            if (blockExpired || failureWindowExpired) iterator.remove()
        }
    }

    private fun failureReason(stage: String, error: Throwable): String =
        "${stage}:${error.javaClass.simpleName}".take(96)

    private fun keyPrefix(context: Context?, dcId: Int, host: String, address: String, networkHandle: Long? = null): String =
        "${networkKey(context, networkHandle)}|dc=$dcId|wss|${host.lowercase(java.util.Locale.US)}|$address|443|stage="

    private fun key(context: Context?, dcId: Int, host: String, address: String, stage: String, networkHandle: Long? = null): String =
        keyPrefix(context, dcId, host, address, networkHandle) + stage.lowercase(java.util.Locale.US).take(32)

    private fun networkKey(context: Context?, networkHandle: Long? = null): String {
        if (networkHandle != null && networkHandle > 0L) return "network-$networkHandle"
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
    private val dcId: Int = 0,
    /** IPv6 is enabled only for a verified physical DIRECT route; AWG remains IPv4-only until its source verifier supports IPv6. */
    private val allowIpv6: Boolean = false,
    private val cacheNetworkHandle: Long? = null,
) {
    fun connect(
        host: String,
        path: String = "/apiws",
        connectAddress: String = host,
    ): MtProtoWebSocketConnection {
        require(host.isNotBlank() && !host.contains('/') && !host.contains(':'))
        require(connectAddress.isNotBlank() && connectAddress.none { it == '/' || it.isWhitespace() })
        require(path.startsWith("/") && path.none { it == '\r' || it == '\n' })
        record("mtproto_ws_connect_started", details = mapOf("endpoint" to host))

        // Resolve once, then run the complete TCP -> TLS -> HTTP Upgrade chain
        // independently for every permitted address family. A TCP-connected socket
        // is not reusable after a TLS abort (notably during Android network handover).
        val addresses = try {
            resolveHost(connectAddress).filter { it is Inet4Address || (allowIpv6 && com.kotestrategyz.core.MtProtoIpv6AddressPolicy.isGlobalUnicast(it)) }
        } catch (error: Exception) {
            // DNS is a configuration/route-resolution failure, never an IP
            // transport verdict. Keep it observable but outside the negative cache.
            record("mtproto_ws_dns_failed", "WARN", mapOf(
                "endpoint" to host,
                "stage" to "dns",
                "reason" to error.javaClass.simpleName,
                "negative_cache" to "false",
            ))
            throw IOException("MTPROTO_WS_DNS_FAILED", error)
        }
        if (addresses.isEmpty()) throw IOException("MTPROTO_WS_NO_ALLOWED_ADDRESS")
        record("mtproto_ws_dns_resolved", details = mapOf(
            "endpoint" to host,
            "ipv4_count" to addresses.count { it is Inet4Address }.toString(),
            "ipv6_count" to addresses.count { it is Inet6Address }.toString(),
            "ipv6_enabled" to allowIpv6.toString(),
        ))

        var lastError: Exception? = null
        var lastFailureStage = "dns"
        for (address in addresses.distinctBy { it.hostAddress }) {
            val addressFamily = if (address is Inet6Address) "ipv6" else "ipv4"
            val addressText = address.hostAddress.orEmpty()
            if (useNegativeCache && MtProtoWsFailureCache.isFailed(eventContext, dcId, host, addressText, networkHandle = cacheNetworkHandle)) {
                lastFailureStage = "negative_cache"
                record("mtproto_ws_candidate_skipped_negative_cache", "WARN", mapOf(
                    "endpoint" to host,
                    "address" to addressText,
                    "stage" to "tcp_connect",
                    "reason" to "negative_cache",
                    "retry_in_ms" to MtProtoWsFailureCache.remainingMillis(eventContext, dcId, host, addressText, networkHandle = cacheNetworkHandle).toString(),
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
                record("mtproto_ws_address_attempt", details = mapOf(
                    "endpoint" to host,
                    "address" to address.hostAddress.orEmpty(),
                    "address_family" to addressFamily,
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
                    "address_family" to addressFamily,
                ))

                failureStage = "tls_handshake"
                if (useNegativeCache && MtProtoWsFailureCache.isFailed(
                        eventContext, dcId, host, addressText, failureStage, cacheNetworkHandle,
                    )
                ) {
                    record("mtproto_ws_candidate_skipped_negative_cache", "WARN", mapOf(
                        "endpoint" to host,
                        "address" to addressText,
                        "stage" to failureStage,
                        "retry_in_ms" to MtProtoWsFailureCache.remainingMillis(
                            eventContext, dcId, host, addressText, failureStage, cacheNetworkHandle,
                        ).toString(),
                    ))
                    throw IOException("MTPROTO_TLS_STAGE_NEGATIVE_CACHE")
                }
                val tls = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                    .createSocket(candidate, host, 443, true) as SSLSocket
                val tlsTimeoutMillis = minOf(tlsHandshakeTimeoutMillis, remainingTimeout(deadline))
                tls.soTimeout = tlsTimeoutMillis
                configureSni(tls, host)
                record("mtproto_ws_tls_client_hello_started", details = mapOf(
                    "endpoint" to host,
                    "address" to address.hostAddress.orEmpty(),
                    "sni" to host,
                    "address_family" to addressFamily,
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
                MtProtoWsFailureCache.markSucceeded(eventContext, dcId, host, addressText, cacheNetworkHandle)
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
                lastFailureStage = failureStage
                if (useNegativeCache) {
                    MtProtoWsFailureCache.markFailed(eventContext, dcId, host, addressText, failureStage, error, cacheNetworkHandle)
                }
                record("mtproto_ws_connect_failed", "WARN", mapOf(
                    "endpoint" to host,
                    "address" to address.hostAddress.orEmpty(),
                    "stage" to failureStage,
                    "address_family" to addressFamily,
                    "reason" to error.javaClass.simpleName,
                    "elapsed_ms" to (android.os.SystemClock.elapsedRealtime() - attemptStarted).toString(),
                    "detail" to (error.message ?: "no_message").take(120),
                ))
                runCatching { candidate.close() }
            }
        }
        throw IOException("MTPROTO_WEBSOCKET_ROUTE_FAILED:$lastFailureStage", lastError)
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
