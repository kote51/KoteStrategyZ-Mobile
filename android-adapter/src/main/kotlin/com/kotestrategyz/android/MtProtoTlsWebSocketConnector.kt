package com.kotestrategyz.android

import android.content.Context
import android.os.Build
import android.util.Base64
import com.kotestrategyz.core.WebSocketFrameCodec
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * TLS WebSocket connector for the Telegram MTProto relay.
 * The caller supplies a socket-preparation policy. In ByeDPI mode it bypasses
 * KSZ's TUN; in AmneziaWG mode it deliberately leaves sockets unprotected so
 * Android routes them through the active AWG tunnel.
 */
class MtProtoTlsWebSocketConnector(
    private val prepareSocket: (Socket) -> Boolean,
    private val connectTimeoutMillis: Int = 10_000,
    private val maxHandshakeHeaderBytes: Int = 16 * 1024,
    private val eventContext: Context? = null,
    private val verifyConnected: ((Socket) -> Boolean)? = null,
    private val resolveHost: (String) -> Array<InetAddress> = { InetAddress.getAllByName(it) },
) {
    fun connect(
        host: String,
        path: String = "/apiws",
        connectAddress: String = host,
    ): MtProtoWebSocketConnection {
        require(host.isNotBlank() && !host.contains('/') && !host.contains(':'))
        require(connectAddress.isNotBlank() && !connectAddress.contains('/') && !connectAddress.contains(':'))
        require(path.startsWith("/") && !path.contains("\r") && !path.contains("\n"))
        record("mtproto_ws_connect_started", details = mapOf("endpoint" to host))
        // AWG profiles currently validated by KSZ guarantee a full IPv4 route,
        // not an IPv6 default route. A hostname Socket connect may select AAAA
        // first on Wi-Fi and silently bypass/fail outside the AWG tunnel. Resolve
        // explicitly and try every IPv4 address while preserving hostname for SNI.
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
            "ipv6_ignored" to "true"
        ))
        var lastError: Exception? = null
        var raw: Socket? = null
        var tls: SSLSocket? = null
        for (address in ipv4) {
            val candidate = Socket()
            try {
                if (!prepareSocket(candidate)) throw IOException("VPN_SOCKET_ROUTE_BIND_FAILED")
                candidate.tcpNoDelay = true
                record("mtproto_ws_ipv4_attempt", details = mapOf("endpoint" to host, "address" to address.hostAddress.orEmpty()))
                candidate.connect(InetSocketAddress(address, 443), connectTimeoutMillis)
                if (verifyConnected != null && !verifyConnected.invoke(candidate)) {
                    throw IOException("VPN_SOCKET_LEAK_BLOCKED")
                }
                raw = candidate
                record("mtproto_ws_tcp_connected", details = mapOf("endpoint" to host, "family" to "IPv4", "stage" to "connect"))
                candidate.soTimeout = connectTimeoutMillis
                tls = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                    .createSocket(candidate, host, 443, true) as SSLSocket
                break
            } catch (error: Exception) {
                lastError = error
                record("mtproto_ws_ipv4_attempt_failed", "WARN", mapOf(
                    "endpoint" to host,
                    "address" to address.hostAddress.orEmpty(),
                    "reason" to error.javaClass.simpleName
                ))
                runCatching { candidate.close() }
            }
        }
        val connectedRaw = raw ?: throw IOException("MTPROTO_WS_IPV4_CONNECT_FAILED", lastError)
        val connectedTls = tls ?: run {
            runCatching { connectedRaw.close() }
            throw IOException("MTPROTO_WS_TLS_SOCKET_FAILED")
        }
        var failureStage = "tls_handshake"
        try {
            connectedTls.let { socket ->
            val tls = socket
            configureSni(tls, host)
            tls.startHandshake()
            record("mtproto_ws_tls_ready", details = mapOf("endpoint" to host, "stage" to "first_byte"))
            failureStage = "websocket_upgrade"
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, tls.session)) {
                throw SSLException("WebSocket TLS hostname verification failed")
            }

            val nonce = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val key = Base64.encodeToString(nonce, Base64.NO_WRAP)
            val request = buildString {
                append("GET ").append(path).append(" HTTP/1.1\r\n")
                append("Host: ").append(host).append("\r\n")
                append("Upgrade: websocket\r\n")
                append("Connection: Upgrade\r\n")
                append("Sec-WebSocket-Key: ").append(key).append("\r\n")
                append("Sec-WebSocket-Version: 13\r\n")
                append("Sec-WebSocket-Protocol: binary\r\n")
                append("Origin: https://web.telegram.org\r\n")
                append("User-Agent: Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36\r\n")
                append("\r\n")
            }
            tls.outputStream.write(request.toByteArray(Charsets.US_ASCII))
            tls.outputStream.flush()

            val headers = readUpgradeHeaders(tls, maxHandshakeHeaderBytes)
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
            record("mtproto_ws_upgrade_succeeded", details = mapOf("endpoint" to host))
            return MtProtoWebSocketConnection(tls)
            }
        } catch (error: Exception) {
            record("mtproto_ws_connect_failed", "WARN", mapOf(
                "endpoint" to host,
                "stage" to failureStage,
                "reason" to error.javaClass.simpleName,
                "detail" to (error.message ?: "no_message").take(120)
            ))
            runCatching { connectedRaw.close() }
            throw error
        }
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

    fun receiveMessage(): ByteArray? = codec.readMessage(socket.inputStream, output)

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
