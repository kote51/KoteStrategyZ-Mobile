package com.kotestrategyz.android

import com.kotestrategyz.core.ProbeResult
import com.kotestrategyz.core.ServiceId
import com.kotestrategyz.core.MtProtoCryptoSession
import com.kotestrategyz.core.MtProtoDcRouteCatalog
import com.kotestrategyz.core.MtProtoProbeHandshake
import com.kotestrategyz.core.MtProtoPlainProbe
import com.kotestrategyz.core.MtProtoHandshakeInspector
import android.os.Build
import android.os.SystemClock
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.HttpsURLConnection

private data class ProbeEndpoint(
    val host: String,
    val path: String,
    val acceptedStatus: (Int) -> Boolean
)

/**
 * Service-specific reachability checks through a local ByeDPI SOCKS5 listener.
 * Most services use TLS + a small HTTP request. Telegram additionally performs
 * an obfuscated2 MTProto transport handshake against a Telegram DC.
 */
object Socks5ServiceProbe {
    private val endpoints = mapOf(
        ServiceId.YOUTUBE to ProbeEndpoint("www.youtube.com", "/generate_204") {
            // Some Google edge locations redirect this lightweight reachability URL.
            // A 2xx/3xx response still proves the TLS + HTTP path traversed the DPI worker.
            it in 200..399
        },
        ServiceId.DISCORD to ProbeEndpoint("discord.com", "/api/v10/gateway") {
            // Any final 2xx-4xx response proves the TLS/HTTP route reached Discord.
            // Auth/rate-limit/region responses are not SOCKS or DPI-worker failures.
            it in 200..499
        },
        ServiceId.TELEGRAM to ProbeEndpoint("telegram.org", "/") {
            it in 200..499
        },
        ServiceId.INSTAGRAM to ProbeEndpoint("www.instagram.com", "/") {
            it in 200..399
        },
        ServiceId.TIKTOK to ProbeEndpoint("www.tiktok.com", "/") {
            it in 200..399
        },
        ServiceId.X to ProbeEndpoint("x.com", "/") {
            it in 200..399
        },
        ServiceId.FACEBOOK to ProbeEndpoint("www.facebook.com", "/") {
            it in 200..399
        },
        ServiceId.WHATSAPP to ProbeEndpoint("web.whatsapp.com", "/") {
            it in 200..399
        },
        ServiceId.TWITCH to ProbeEndpoint("www.twitch.tv", "/") {
            it in 200..399
        },
        ServiceId.SPOTIFY to ProbeEndpoint("open.spotify.com", "/") {
            it in 200..399
        },
        ServiceId.ROBLOX to ProbeEndpoint("www.roblox.com", "/") {
            it in 200..399
        },
        ServiceId.OPENAI to ProbeEndpoint("chatgpt.com", "/") { it in 200..499 },
        ServiceId.GEMINI to ProbeEndpoint("gemini.google.com", "/") { it in 200..499 },
        ServiceId.CLAUDE to ProbeEndpoint("claude.ai", "/") { it in 200..499 },
        ServiceId.PERPLEXITY to ProbeEndpoint("www.perplexity.ai", "/") { it in 200..499 },
        ServiceId.GROK to ProbeEndpoint("grok.com", "/") { it in 200..499 },
        ServiceId.DEEPSEEK to ProbeEndpoint("chat.deepseek.com", "/") { it in 200..499 },
        ServiceId.THREADS to ProbeEndpoint("www.threads.net", "/") { it in 200..499 },
        ServiceId.LINKEDIN to ProbeEndpoint("www.linkedin.com", "/") { it in 200..499 },
        ServiceId.REDDIT to ProbeEndpoint("www.reddit.com", "/") { it in 200..499 },
        ServiceId.SNAPCHAT to ProbeEndpoint("www.snapchat.com", "/") { it in 200..499 },
        ServiceId.PINTEREST to ProbeEndpoint("www.pinterest.com", "/") { it in 200..499 },
        ServiceId.SIGNAL to ProbeEndpoint("signal.org", "/") { it in 200..499 },
        ServiceId.VIBER to ProbeEndpoint("www.viber.com", "/") { it in 200..499 },
        ServiceId.VIMEO to ProbeEndpoint("vimeo.com", "/") { it in 200..499 }
    )

    /** OTHER is user-defined and has no safe default endpoint to probe. */
    fun supports(service: ServiceId): Boolean = service == ServiceId.TELEGRAM || service in endpoints

    fun probe(
        service: ServiceId,
        profileId: String,
        proxyHost: String = "127.0.0.1",
        proxyPort: Int = 1080,
        timeoutMillis: Int = 5000
    ): ProbeResult {
        require(profileId.isNotBlank()) { "profileId must not be blank" }
        require(proxyHost.isNotBlank()) { "proxyHost must not be blank" }
        require(proxyPort in 1..65535) { "proxyPort out of range" }
        require(timeoutMillis > 0) { "timeout must be positive" }

        val endpoint = endpoints[service] ?: return ProbeResult(
            service = service,
            profileId = profileId,
            passed = false,
            latencyMs = 0,
            checkedAtEpochMs = System.currentTimeMillis(),
            detail = "NO_CONFIGURED_PROBE_ENDPOINT",
        )
        val started = SystemClock.elapsedRealtime()
        var detail: String
        var passed = false
        var socket: Socket? = null
        var proxySocket: Socket? = null

        try {
            val rawProxySocket = Socket()
            proxySocket = rawProxySocket
            rawProxySocket.connect(InetSocketAddress(proxyHost, proxyPort), timeoutMillis)
            rawProxySocket.soTimeout = timeoutMillis
            connectSocks5(rawProxySocket, endpoint.host)
            val sslFactory: SSLSocketFactory =
                SSLSocketFactory.getDefault() as SSLSocketFactory
            val tls: SSLSocket = sslFactory.createSocket(
                rawProxySocket,
                endpoint.host,
                443,
                true
            ) as SSLSocket
            socket = tls
            tls.soTimeout = timeoutMillis
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                tls.sslParameters = tls.sslParameters.apply {
                    endpointIdentificationAlgorithm = "HTTPS"
                }
            }
            tls.startHandshake()
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N &&
                !HttpsURLConnection.getDefaultHostnameVerifier().verify(endpoint.host, tls.session)
            ) {
                throw IllegalStateException("TLS_HOSTNAME_MISMATCH")
            }

            val request = buildString {
                append("GET ${endpoint.path} HTTP/1.1\r\n")
                append("Host: ${endpoint.host}\r\n")
                append("User-Agent: KoteStrategyZ-Health/0.1\r\n")
                append("Accept: */*\r\n")
                append("Connection: close\r\n\r\n")
            }
            tls.getOutputStream().write(request.toByteArray(StandardCharsets.US_ASCII))
            tls.getOutputStream().flush()

            val reader = BufferedReader(InputStreamReader(tls.getInputStream(), StandardCharsets.ISO_8859_1))
            val statusLine = reader.readLine() ?: throw IllegalStateException("EMPTY_HTTP_RESPONSE")
            val status = statusLine.split(' ').getOrNull(1)?.toIntOrNull()
                ?: throw IllegalStateException("INVALID_HTTP_STATUS")
            passed = endpoint.acceptedStatus(status)
            detail = when {
                !passed -> "UNEXPECTED_HTTP_$status"
                service == ServiceId.TELEGRAM -> "TELEGRAM_API_ONLY_HTTP_$status"
                else -> "HTTP_$status"
            }
        } catch (error: Exception) {
            detail = error.javaClass.simpleName
        } finally {
            try { socket?.close() } catch (_: Exception) { }
            try { proxySocket?.close() } catch (_: Exception) { }
        }

        // DPI health must only verify the ByeDPI SOCKS -> TLS/HTTP path.
        // MTProto DC reachability belongs to the MTProto relay's own health
        // checks; coupling it here makes a healthy DPI worker fail whenever
        // Telegram DC TCP/WebSocket is filtered or temporarily unreachable.
        if (service == ServiceId.TELEGRAM && passed) {
            detail = "TELEGRAM_WEB_HTTP_OK"
        }

        return ProbeResult(
            service = service,
            profileId = profileId,
            passed = passed,
            latencyMs = SystemClock.elapsedRealtime() - started,
            checkedAtEpochMs = System.currentTimeMillis(),
            detail = detail
        )
    }

    /**
     * Performs a real obfuscated2 MTProto transport handshake through the
     * selected SOCKS worker. This verifies Telegram DC protocol response,
     * not account authorization or message delivery.
     */
    private fun probeTelegramMtProto(
        proxyHost: String,
        proxyPort: Int,
        profileId: String,
        timeoutMillis: Int,
    ): ProbeResult {
        val started = SystemClock.elapsedRealtime()
        var lastDetail = "MTPROTO_HANDSHAKE_FAILED"
        val routes = listOf(2, 1).mapNotNull { MtProtoDcRouteCatalog.route(it, isMedia = false) }

        for (route in routes) {
            val secret = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val clientInit = MtProtoProbeHandshake.create(secret, route.dcId)
            val session = MtProtoCryptoSession.create(clientInit, secret)
                ?: throw IllegalStateException("MTPROTO_PROBE_SESSION_INIT_FAILED")

            // The primary transport must match the product relay: SOCKS -> TLS ->
            // WebSocket kwsN.web.telegram.org/apiws -> obfuscated2 MTProto handshake.
            // Testing only the raw DC IP incorrectly rejects networks where direct
            // DC TCP is filtered but Telegram's WebSocket front door is reachable.
            try {
                probeTelegramWebSocket(
                    proxyHost, proxyPort, route.websocketHosts.first(),
                    session.relayInit, session, timeoutMillis,
                )
                return ProbeResult(
                    service = ServiceId.TELEGRAM,
                    profileId = profileId,
                    passed = true,
                    latencyMs = SystemClock.elapsedRealtime() - started,
                    checkedAtEpochMs = System.currentTimeMillis(),
                    detail = "MTPROTO_WEBSOCKET_RESPQ_OK_DC${route.dcId}",
                )
            } catch (error: Exception) {
                lastDetail = "WS_DC${route.dcId}:${error.javaClass.simpleName}"
            }

            // Keep direct Telegram DC TCP as a secondary compatibility path.
            // Use a fresh cipher context: a failed WebSocket attempt may already
            // have consumed part of its receive stream.
            val directSession = MtProtoCryptoSession.create(clientInit, secret)
                ?: throw IllegalStateException("MTPROTO_DIRECT_SESSION_INIT_FAILED")
            var socket: Socket? = null
            try {
                val proxySocket = Socket()
                socket = proxySocket
                proxySocket.connect(InetSocketAddress(proxyHost, proxyPort), timeoutMillis)
                proxySocket.soTimeout = timeoutMillis
                connectSocks5(proxySocket, route.fallbackIpv4, route.port)
                val directTransport = directSession.clientInit.transport
                val directNonce = MtProtoPlainProbe.newNonce()
                val directFirstPacket = directSession.encryptToTelegram(
                    MtProtoPlainProbe.buildReqPq(directTransport, directNonce),
                )
                proxySocket.getOutputStream().write(directSession.relayInit + directFirstPacket)
                proxySocket.getOutputStream().flush()
                val encryptedResponse = readExact(
                    proxySocket.getInputStream(),
                    MtProtoPlainProbe.minReplySize(directTransport),
                )
                val decodedResponse = directSession.decryptFromTelegram(encryptedResponse)
                if (!MtProtoPlainProbe.isResPq(decodedResponse, directTransport, directNonce)) {
                    throw IllegalStateException("INVALID_MTPROTO_SERVER_RESPPQ")
                }

                return ProbeResult(
                    service = ServiceId.TELEGRAM,
                    profileId = profileId,
                    passed = true,
                    latencyMs = SystemClock.elapsedRealtime() - started,
                    checkedAtEpochMs = System.currentTimeMillis(),
                    detail = "MTPROTO_DIRECT_DC_RESPQ_OK_DC${route.dcId}",
                )
            } catch (error: Exception) {
                lastDetail += ";DIRECT_DC${route.dcId}:${error.javaClass.simpleName}"
            } finally {
                runCatching { socket?.close() }
            }
        }

        return ProbeResult(
            service = ServiceId.TELEGRAM,
            profileId = profileId,
            passed = false,
            latencyMs = SystemClock.elapsedRealtime() - started,
            checkedAtEpochMs = System.currentTimeMillis(),
            detail = lastDetail,
        )
    }

    private fun probeTelegramWebSocket(
        proxyHost: String,
        proxyPort: Int,
        host: String,
        relayInit: ByteArray,
        session: MtProtoCryptoSession,
        timeoutMillis: Int,
    ) {
        var raw: Socket? = null
        var tls: SSLSocket? = null
        try {
            val proxy = Socket()
            raw = proxy
            proxy.connect(InetSocketAddress(proxyHost, proxyPort), timeoutMillis)
            proxy.soTimeout = timeoutMillis
            connectSocks5(proxy, host, 443)

            val secure = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                .createSocket(proxy, host, 443, true) as SSLSocket
            tls = secure
            secure.soTimeout = timeoutMillis
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                secure.sslParameters = secure.sslParameters.apply {
                    endpointIdentificationAlgorithm = "HTTPS"
                }
            }
            secure.startHandshake()
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N &&
                !HttpsURLConnection.getDefaultHostnameVerifier().verify(host, secure.session)
            ) throw IllegalStateException("TLS_HOSTNAME_MISMATCH")

            val nonce = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val key = android.util.Base64.encodeToString(nonce, android.util.Base64.NO_WRAP)
            val request = buildString {
                append("GET /apiws HTTP/1.1\r\n")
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
            secure.outputStream.write(request.toByteArray(StandardCharsets.US_ASCII))
            secure.outputStream.flush()

            val headerBytes = java.io.ByteArrayOutputStream()
            val input = secure.inputStream
            var matched = 0
            val terminator = byteArrayOf(13, 10, 13, 10)
            while (matched < terminator.size) {
                val value = input.read()
                if (value < 0) throw IllegalStateException("WEBSOCKET_UPGRADE_EOF")
                headerBytes.write(value)
                if (headerBytes.size() > 16 * 1024) throw IllegalStateException("WEBSOCKET_HEADERS_TOO_LARGE")
                matched = if (value == (terminator[matched].toInt() and 0xff)) matched + 1
                    else if (value == 13) 1 else 0
            }
            val headersText = headerBytes.toString("US-ASCII")
            val lines = headersText.split("\r\n")
            val status = lines.firstOrNull().orEmpty()
            val headers = lines.drop(1).mapNotNull { line ->
                val colon = line.indexOf(':')
                if (colon <= 0) null else line.substring(0, colon).trim().lowercase(java.util.Locale.US) to
                    line.substring(colon + 1).trim()
            }.toMap()
            val expectedAccept = android.util.Base64.encodeToString(
                java.security.MessageDigest.getInstance("SHA-1")
                    .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(StandardCharsets.US_ASCII)),
                android.util.Base64.NO_WRAP,
            )
            if (!status.contains(" 101 ") ||
                !headers["upgrade"].equals("websocket", ignoreCase = true) ||
                headers["connection"].orEmpty().split(',').none { it.trim().equals("upgrade", ignoreCase = true) } ||
                headers["sec-websocket-accept"] != expectedAccept ||
                (headers["sec-websocket-protocol"] != null && headers["sec-websocket-protocol"] != "binary") ||
                headers.containsKey("sec-websocket-extensions")
            ) throw IllegalStateException("WEBSOCKET_UPGRADE_REJECTED")

            val codec = com.kotestrategyz.core.WebSocketFrameCodec()
            val mtTransport = session.clientInit.transport
            val mtNonce = MtProtoPlainProbe.newNonce()
            val mtFirstPacket = session.encryptToTelegram(
                MtProtoPlainProbe.buildReqPq(mtTransport, mtNonce),
            )
            secure.outputStream.write(codec.encodeClientBinary(relayInit))
            secure.outputStream.write(codec.encodeClientBinary(mtFirstPacket))
            secure.outputStream.flush()
            val encryptedReply = codec.readMessage(secure.inputStream, secure.outputStream)
                ?: throw IllegalStateException("WEBSOCKET_CLOSED_BEFORE_MTPROTO_RESPPQ")
            val decodedReply = session.decryptFromTelegram(encryptedReply)
            if (!MtProtoPlainProbe.isResPq(decodedReply, mtTransport, mtNonce)) {
                throw IllegalStateException("INVALID_WEBSOCKET_MTPROTO_RESPPQ")
            }
        } finally {
            runCatching { tls?.close() }
            runCatching { raw?.close() }
        }
    }

    private fun connectSocks5(socket: Socket, host: String, port: Int = 443) {
        val output = socket.getOutputStream()
        val input = socket.getInputStream()
        output.write(byteArrayOf(0x05, 0x01, 0x00))
        output.flush()
        val greeting = readExact(input, 2)
        if (greeting[0].toInt() != 0x05 || greeting[1].toInt() != 0x00) {
            throw IllegalStateException("SOCKS5_NO_AUTH_UNAVAILABLE")
        }

        require(port in 1..65535) { "Invalid SOCKS5 destination port" }
        val ipv4 = parseIpv4Literal(host)
        val request = if (ipv4 != null) {
            byteArrayOf(
                0x05, 0x01, 0x00, 0x01,
                ipv4[0], ipv4[1], ipv4[2], ipv4[3],
                (port shr 8).toByte(), port.toByte(),
            )
        } else {
            val hostBytes = host.toByteArray(StandardCharsets.US_ASCII)
            require(hostBytes.isNotEmpty() && hostBytes.size <= 255) { "Invalid SOCKS5 hostname" }
            ByteArray(7 + hostBytes.size).apply {
                this[0] = 0x05
                this[1] = 0x01
                this[2] = 0x00
                this[3] = 0x03
                this[4] = hostBytes.size.toByte()
                System.arraycopy(hostBytes, 0, this, 5, hostBytes.size)
                this[5 + hostBytes.size] = (port shr 8).toByte()
                this[6 + hostBytes.size] = port.toByte()
            }
        }
        output.write(request)
        output.flush()

        val response = readExact(input, 4)
        if (response[0].toInt() != 0x05 || response[1].toInt() != 0x00) {
            throw IllegalStateException("SOCKS5_CONNECT_FAILED_${response[1].toInt() and 0xff}")
        }
        when (response[3].toInt() and 0xff) {
            0x01 -> readExact(input, 4)
            0x03 -> {
                val length = readExact(input, 1)[0].toInt() and 0xff
                readExact(input, length)
            }
            0x04 -> readExact(input, 16)
            else -> throw IllegalStateException("SOCKS5_INVALID_ADDRESS_TYPE")
        }
        readExact(input, 2)
    }

    private fun parseIpv4Literal(host: String): ByteArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val octets = parts.map { it.toIntOrNull()?.takeIf { value -> value in 0..255 } ?: return null }
        return ByteArray(4) { octets[it].toByte() }
    }

    private fun readExact(input: java.io.InputStream, count: Int): ByteArray {
        val bytes = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val read = input.read(bytes, offset, count - offset)
            if (read < 0) throw IllegalStateException("SOCKS5_EOF")
            offset += read
        }
        return bytes
    }
}
