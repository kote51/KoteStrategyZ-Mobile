package com.kotestrategyz.android

import com.kotestrategyz.core.ProbeResult
import com.kotestrategyz.core.ServiceId
import com.kotestrategyz.core.MtProtoCryptoSession
import com.kotestrategyz.core.MtProtoDcRouteCatalog
import com.kotestrategyz.core.MtProtoProbeHandshake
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
            it == 200 || it == 204
        },
        ServiceId.DISCORD to ProbeEndpoint("discord.com", "/api/v10/gateway") {
            it == 200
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
        }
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

        if (service == ServiceId.TELEGRAM) {
            val webDetail = detail
            val dc = probeTelegramMtProto(proxyHost, proxyPort, profileId, timeoutMillis)
            passed = dc.passed
            detail = "WEB:${webDetail};MTPROTO:${dc.detail.orEmpty()}"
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
            var socket: Socket? = null
            try {
                val secret = ByteArray(16).also { SecureRandom().nextBytes(it) }
                val clientInit = MtProtoProbeHandshake.create(secret, route.dcId)
                val session = MtProtoCryptoSession.create(clientInit, secret)
                    ?: throw IllegalStateException("MTPROTO_PROBE_SESSION_INIT_FAILED")

                val proxySocket = Socket()
                socket = proxySocket
                proxySocket.connect(InetSocketAddress(proxyHost, proxyPort), timeoutMillis)
                proxySocket.soTimeout = timeoutMillis
                connectSocks5(proxySocket, route.fallbackIpv4, route.port)
                proxySocket.getOutputStream().write(session.relayInit)
                proxySocket.getOutputStream().flush()

                val encryptedResponse = readExact(proxySocket.getInputStream(), MtProtoHandshakeInspector.HANDSHAKE_SIZE)
                val decodedResponse = session.decryptFromTelegram(encryptedResponse)
                if (decodedResponse.size != MtProtoHandshakeInspector.HANDSHAKE_SIZE ||
                    decodedResponse.all { it == 0.toByte() }
                ) {
                    throw IllegalStateException("INVALID_MTPROTO_SERVER_HANDSHAKE")
                }

                return ProbeResult(
                    service = ServiceId.TELEGRAM,
                    profileId = profileId,
                    passed = true,
                    latencyMs = SystemClock.elapsedRealtime() - started,
                    checkedAtEpochMs = System.currentTimeMillis(),
                    detail = "MTPROTO_OBFUSCATED_HANDSHAKE_OK_DC${route.dcId}",
                )
            } catch (error: Exception) {
                lastDetail = "DC${route.dcId}:${error.javaClass.simpleName}"
            } finally {
                try { socket?.close() } catch (_: Exception) { }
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
