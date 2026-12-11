package com.kotestrategyz.android

import android.net.Network
import android.os.SystemClock
import com.kotestrategyz.core.DnsProvider
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * DNS-over-HTTPS wire transport bound to the supplied Android Network.
 *
 * Callers must pass the exact active AmneziaWG VPN Network. Bootstrap endpoints
 * are numeric IP literals so resolving the DoH hostname cannot recurse through
 * the DNS interception path. TLS always authenticates the provider hostname;
 * bootstrap IPs are never treated as certificate identities.
 *
 * This is a transport primitive, not yet a TUN DNS interceptor or resolver
 * selector. It deliberately emits no query names or DNS payloads to logs.
 */
class DnsOverHttpsTransport(
    private val connectTimeoutMillis: Int = DEFAULT_TIMEOUT_MILLIS,
    private val readTimeoutMillis: Int = DEFAULT_TIMEOUT_MILLIS,
) {
    init {
        require(connectTimeoutMillis in 1..30_000)
        require(readTimeoutMillis in 1..30_000)
    }

    fun query(
        network: Network,
        provider: DnsProvider,
        dnsMessage: ByteArray,
    ): DnsOverHttpsResult {
        require(dnsMessage.size in DNS_HEADER_SIZE..MAX_QUERY_BYTES) { "DNS_QUERY_SIZE_INVALID" }
        require((dnsMessage[2].toInt() and 0x80) == 0) { "DNS_QUERY_EXPECTED" }
        val endpointUri = java.net.URI(provider.dohUrl)
        require(endpointUri.scheme.equals("https", ignoreCase = true)) { "DOH_HTTPS_REQUIRED" }
        require(!endpointUri.host.isNullOrBlank() && endpointUri.userInfo == null) { "DOH_ENDPOINT_INVALID" }
        val endpoint = endpointUri.toURL()
        val port = if (endpoint.port == -1) 443 else endpoint.port
        require(port == 443) { "DOH_PORT_NOT_ALLOWED" }
        val path = (endpoint.file.ifBlank { "/dns-query" }).takeIf { it.startsWith("/") }
            ?: throw IllegalArgumentException("DOH_PATH_INVALID")

        var lastFailure: IOException? = null
        for (bootstrap in provider.bootstrapAddresses) {
            val address = parseNumericAddress(bootstrap)
            try {
                val started = SystemClock.elapsedRealtime()
                val response = exchange(network, address, endpoint.host, port, path, dnsMessage)
                return DnsOverHttpsResult(
                    message = response,
                    elapsedMillis = SystemClock.elapsedRealtime() - started,
                    bootstrapAddress = address.hostAddress ?: bootstrap,
                    providerId = provider.id,
                )
            } catch (error: SSLPeerUnverifiedException) {
                // A hostname/certificate mismatch is a security failure, not a
                // reason to silently try another identity or downgrade transport.
                throw IOException("DOH_TLS_IDENTITY_REJECTED", error)
            } catch (error: IOException) {
                lastFailure = error
            }
        }
        throw IOException("DOH_ALL_BOOTSTRAP_ENDPOINTS_FAILED", lastFailure)
    }

    private fun exchange(
        network: Network,
        address: InetAddress,
        host: String,
        port: Int,
        path: String,
        dnsMessage: ByteArray,
    ): ByteArray {
        val raw = network.socketFactory.createSocket()
        var tls: SSLSocket? = null
        try {
            raw.connect(InetSocketAddress(address, port), connectTimeoutMillis)
            raw.soTimeout = readTimeoutMillis
            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            tls = factory.createSocket(raw, host, port, true) as SSLSocket
            tls.soTimeout = readTimeoutMillis
            tls.sslParameters = tls.sslParameters.apply {
                endpointIdentificationAlgorithm = "HTTPS"
            }
            tls.startHandshake()

            val output = BufferedOutputStream(tls.outputStream)
            val headers = buildString {
                append("POST ").append(path).append(" HTTP/1.1\r\n")
                append("Host: ").append(host).append("\r\n")
                append("Accept: application/dns-message\r\n")
                append("Content-Type: application/dns-message\r\n")
                append("Content-Length: ").append(dnsMessage.size).append("\r\n")
                append("Connection: close\r\n")
                append("\r\n")
            }.toByteArray(Charsets.US_ASCII)
            output.write(headers)
            output.write(dnsMessage)
            output.flush()

            val input = BufferedInputStream(tls.inputStream)
            val statusLine = readAsciiLine(input, MAX_HTTP_LINE_BYTES)
                ?: throw EOFException("DOH_HTTP_STATUS_MISSING")
            val status = statusLine.split(' ').getOrNull(1)?.toIntOrNull()
                ?: throw IOException("DOH_HTTP_STATUS_INVALID")
            val responseHeaders = readHeaders(input)
            if (status != 200) throw IOException("DOH_HTTP_STATUS_$status")
            val contentType = responseHeaders["content-type"]?.substringBefore(';')?.trim()
            if (!contentType.equals("application/dns-message", ignoreCase = true)) {
                throw IOException("DOH_CONTENT_TYPE_INVALID")
            }
            val body = when {
                responseHeaders["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true ->
                    readChunkedBody(input)
                responseHeaders["content-length"] != null ->
                    readFixedBody(input, responseHeaders.getValue("content-length").toIntOrNull()
                        ?: throw IOException("DOH_CONTENT_LENGTH_INVALID"))
                else -> readUntilEof(input)
            }
            if (body.size !in DNS_HEADER_SIZE..MAX_RESPONSE_BYTES) {
                throw IOException("DOH_RESPONSE_SIZE_INVALID")
            }
            if (body[0] != dnsMessage[0] || body[1] != dnsMessage[1] ||
                (body[2].toInt() and 0x80) == 0
            ) {
                throw IOException("DOH_DNS_RESPONSE_MISMATCH")
            }
            return body
        } finally {
            runCatching { tls?.close() }
            if (tls == null) runCatching { raw.close() }
        }
    }

    private fun parseNumericAddress(value: String): InetAddress {
        val ipv4 = value.matches(Regex("""[0-9]{1,3}(\.[0-9]{1,3}){3}"""))
        val ipv6 = value.contains(':') && value.matches(Regex("""[0-9A-Fa-f:.]+"""))
        if (!ipv4 && !ipv6) throw IOException("DOH_BOOTSTRAP_MUST_BE_IP_LITERAL")
        return try {
            InetAddress.getByName(value)
        } catch (error: Exception) {
            throw IOException("DOH_BOOTSTRAP_INVALID", error)
        }
    }

    private fun readHeaders(input: BufferedInputStream): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        var total = 0
        while (true) {
            val line = readAsciiLine(input, MAX_HTTP_LINE_BYTES) ?: throw EOFException("DOH_HTTP_HEADERS_TRUNCATED")
            total += line.length
            if (total > MAX_HTTP_HEADERS_BYTES) throw IOException("DOH_HTTP_HEADERS_TOO_LARGE")
            if (line.isEmpty()) return headers
            val separator = line.indexOf(':')
            if (separator <= 0) throw IOException("DOH_HTTP_HEADER_INVALID")
            val name = line.substring(0, separator).trim().lowercase()
            val value = line.substring(separator + 1).trim()
            headers[name] = headers[name]?.let { "$it, $value" } ?: value
        }
    }

    private fun readAsciiLine(input: BufferedInputStream, limit: Int): String? {
        val bytes = ByteArrayOutputStream()
        var previous = -1
        while (bytes.size() <= limit) {
            val next = input.read()
            if (next == -1) return if (bytes.size() == 0) null else throw EOFException("DOH_HTTP_LINE_TRUNCATED")
            if (previous == '\r'.code && next == '\n'.code) {
                val value = bytes.toByteArray()
                return String(value, 0, (value.size - 1).coerceAtLeast(0), Charsets.US_ASCII)
            }
            bytes.write(next)
            previous = next
        }
        throw IOException("DOH_HTTP_LINE_TOO_LONG")
    }

    private fun readFixedBody(input: BufferedInputStream, length: Int): ByteArray {
        if (length !in DNS_HEADER_SIZE..MAX_RESPONSE_BYTES) throw IOException("DOH_CONTENT_LENGTH_INVALID")
        val body = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val count = input.read(body, offset, length - offset)
            if (count < 0) throw EOFException("DOH_RESPONSE_BODY_TRUNCATED")
            offset += count
        }
        return body
    }

    private fun readChunkedBody(input: BufferedInputStream): ByteArray {
        val output = ByteArrayOutputStream()
        while (true) {
            val line = readAsciiLine(input, MAX_HTTP_LINE_BYTES)
                ?: throw EOFException("DOH_CHUNK_HEADER_MISSING")
            val sizeToken = line.substringBefore(';').trim()
            val size = sizeToken.toLongOrNull(16) ?: throw IOException("DOH_CHUNK_SIZE_INVALID")
            if (size < 0 || size > MAX_RESPONSE_BYTES || output.size().toLong() + size > MAX_RESPONSE_BYTES) {
                throw IOException("DOH_RESPONSE_SIZE_INVALID")
            }
            if (size == 0L) {
                var trailerBytes = 0
                while (true) {
                    val trailer = readAsciiLine(input, MAX_HTTP_LINE_BYTES)
                        ?: throw EOFException("DOH_CHUNK_TRAILER_TRUNCATED")
                    trailerBytes += trailer.length
                    if (trailerBytes > MAX_HTTP_HEADERS_BYTES) throw IOException("DOH_CHUNK_TRAILERS_TOO_LARGE")
                    if (trailer.isEmpty()) return output.toByteArray()
                }
            }
            val remaining = size.toInt()
            val buffer = ByteArray(minOf(4096, remaining))
            var left = remaining
            while (left > 0) {
                val count = input.read(buffer, 0, minOf(buffer.size, left))
                if (count < 0) throw EOFException("DOH_CHUNK_TRUNCATED")
                output.write(buffer, 0, count)
                left -= count
            }
            if (input.read() != '\r'.code || input.read() != '\n'.code) {
                throw IOException("DOH_CHUNK_TERMINATOR_INVALID")
            }
        }
    }

    private fun readUntilEof(input: BufferedInputStream): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (output.size() + count > MAX_RESPONSE_BYTES) throw IOException("DOH_RESPONSE_SIZE_INVALID")
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    companion object {
        private const val DEFAULT_TIMEOUT_MILLIS = 4_000
        private const val DNS_HEADER_SIZE = 12
        private const val MAX_QUERY_BYTES = 4_096
        private const val MAX_RESPONSE_BYTES = 65_535
        private const val MAX_HTTP_LINE_BYTES = 8_192
        private const val MAX_HTTP_HEADERS_BYTES = 16_384
    }
}

data class DnsOverHttpsResult(
    val message: ByteArray,
    val elapsedMillis: Long,
    val bootstrapAddress: String,
    val providerId: String,
)
