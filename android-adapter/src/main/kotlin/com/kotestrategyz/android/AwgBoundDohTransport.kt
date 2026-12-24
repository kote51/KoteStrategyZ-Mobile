package com.kotestrategyz.android

import android.net.Network
import com.kotestrategyz.core.DnsProvider
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * Bounded RFC 8484 POST transport tied to the exact Android Network supplied
 * by the AWG session resolver. It never falls back to process-default sockets.
 *
 * The caller must pass the verified kszawg VPN Network. Do not activate this
 * transport from DNS interception until internal bootstrap-flow exclusion is
 * implemented; the current stage only provides the network-bound transport.
 */
class AwgBoundDohTransport(
    private val awgNetwork: Network,
    private val provider: DnsProvider,
    private val timeoutMillis: Int = DEFAULT_TIMEOUT_MILLIS,
) {
    init {
        require(timeoutMillis in 1_000..30_000) { "DOH_TIMEOUT_OUT_OF_RANGE" }
        val endpoint = URL(provider.dohUrl)
        require(endpoint.protocol.equals("https", ignoreCase = true) && !endpoint.host.isNullOrBlank()) {
            "DOH_ENDPOINT_MUST_USE_HTTPS"
        }
    }

    @Throws(IOException::class)
    fun query(dnsMessage: ByteArray): ByteArray {
        require(dnsMessage.size in DNS_HEADER_SIZE..MAX_DNS_MESSAGE_SIZE) {
            "DOH_QUERY_SIZE_INVALID"
        }
        val endpoint = URL(provider.dohUrl)
        val connection = awgNetwork.openConnection(endpoint) as? HttpsURLConnection
            ?: throw IOException("DOH_HTTPS_CONNECTION_UNAVAILABLE")
        try {
            connection.connectTimeout = timeoutMillis
            connection.readTimeout = timeoutMillis
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.requestMethod = "POST"
            connection.doInput = true
            connection.doOutput = true
            connection.setRequestProperty("Accept", DNS_MESSAGE_CONTENT_TYPE)
            connection.setRequestProperty("Content-Type", DNS_MESSAGE_CONTENT_TYPE)
            connection.setRequestProperty("Cache-Control", "no-store")
            connection.outputStream.use { output ->
                output.write(dnsMessage)
                output.flush()
            }

            if (connection.responseCode != HttpsURLConnection.HTTP_OK) {
                throw IOException("DOH_HTTP_STATUS_${connection.responseCode}")
            }
            val responseType = connection.contentType
                ?.substringBefore(';')
                ?.trim()
                ?.lowercase()
            if (responseType != DNS_MESSAGE_CONTENT_TYPE) {
                throw IOException("DOH_CONTENT_TYPE_INVALID")
            }
            val response = connection.inputStream.use { readBounded(it) }
            if (response.size < DNS_HEADER_SIZE) {
                throw IOException("DOH_DNS_RESPONSE_TOO_SHORT")
            }
            return response
        } finally {
            connection.disconnect()
        }
    }

    private fun readBounded(input: java.io.InputStream): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (count == 0) continue
            if (output.size() + count > MAX_DNS_MESSAGE_SIZE) {
                throw IOException("DOH_DNS_RESPONSE_TOO_LARGE")
            }
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    companion object {
        private const val DEFAULT_TIMEOUT_MILLIS = 8_000
        private const val DNS_HEADER_SIZE = 12
        private const val MAX_DNS_MESSAGE_SIZE = 4_096
        private const val DNS_MESSAGE_CONTENT_TYPE = "application/dns-message"
    }
}
