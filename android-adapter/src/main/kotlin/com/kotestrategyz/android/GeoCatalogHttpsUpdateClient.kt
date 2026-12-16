package com.kotestrategyz.android

import android.content.Context
import com.kotestrategyz.core.GeoCatalogInstallResult
import com.kotestrategyz.core.GeoCatalogSignatureVerifier
import java.io.ByteArrayOutputStream
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * Bounded HTTPS transport for detached-signed Geo catalog updates.
 *
 * Both resources must use the same HTTPS origin. Redirects are never followed,
 * response bodies are capped while streaming (not just via Content-Length), and
 * the payload is handed to the repository only after both downloads complete.
 * Cryptographic verification and schema/revision validation remain repository-owned.
 *
 * Call from a worker thread; this method performs blocking network I/O.
 */
object GeoCatalogHttpsUpdateClient {
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val MAX_REDIRECTS = 0

    fun downloadAndInstall(
        context: Context,
        payloadUrl: String,
        signatureUrl: String,
    ): GeoCatalogInstallResult {
        val payload = parseHttpsUrl(payloadUrl) ?: return rejected("GEO_URL_INVALID")
        val signature = parseHttpsUrl(signatureUrl) ?: return rejected("GEO_URL_INVALID")
        if (!sameOrigin(payload, signature)) return rejected("GEO_URL_ORIGIN_MISMATCH")

        val payloadBytes = download(payload, GeoCatalogSignatureVerifier.MAX_PAYLOAD_BYTES)
            ?: return rejected(lastFailure ?: "GEO_DOWNLOAD_FAILED")
        val signatureBytes = download(signature, GeoCatalogSignatureVerifier.MAX_SIGNATURE_BYTES)
            ?: return rejected(lastFailure ?: "GEO_DOWNLOAD_FAILED")

        return AmneziaWgController.installSignedGeoCatalog(
            context.applicationContext,
            payloadBytes,
            signatureBytes,
        )
    }

    @Volatile
    private var lastFailure: String? = null

    private fun rejected(reason: String) = GeoCatalogInstallResult.Rejected(reason)

    private fun parseHttpsUrl(value: String): URL? = runCatching {
        require(value.length in 1..2048)
        val url = URL(value)
        require(url.protocol.equals("https", ignoreCase = true))
        require(url.host.isNotBlank() && url.userInfo == null && url.ref == null)
        require(url.port == -1 || url.port in 1..65535)
        url
    }.getOrNull()

    private fun sameOrigin(first: URL, second: URL): Boolean =
        first.protocol.equals(second.protocol, ignoreCase = true) &&
            first.host.equals(second.host, ignoreCase = true) &&
            effectivePort(first) == effectivePort(second)

    private fun effectivePort(url: URL): Int = if (url.port == -1) 443 else url.port

    private fun download(url: URL, maxBytes: Int): ByteArray? {
        lastFailure = null
        var connection: HttpsURLConnection? = null
        return try {
            connection = (url.openConnection() as? HttpsURLConnection)
                ?: return fail("GEO_HTTPS_REQUIRED")
            connection.instanceFollowRedirects = false
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.useCaches = false
            connection.requestMethod = "GET"
            connection.setRequestProperty("Accept", "application/octet-stream, application/json")
            connection.setRequestProperty("Cache-Control", "no-cache")
            connection.connect()

            val status = connection.responseCode
            if (status in 300..399) return fail("GEO_REDIRECT_REJECTED")
            if (status != HttpsURLConnection.HTTP_OK) return fail("GEO_HTTP_STATUS_INVALID")
            val declaredLength = connection.contentLengthLong
            if (declaredLength > maxBytes.toLong()) return fail("GEO_RESPONSE_TOO_LARGE")

            connection.inputStream.use { input ->
                val output = ByteArrayOutputStream(minOf(maxBytes, 64 * 1024))
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size().toLong() + count > maxBytes.toLong()) {
                        return fail("GEO_RESPONSE_TOO_LARGE")
                    }
                    output.write(buffer, 0, count)
                }
                val bytes = output.toByteArray()
                if (bytes.isEmpty()) return fail("GEO_RESPONSE_EMPTY")
                if (declaredLength >= 0 && declaredLength != bytes.size.toLong()) {
                    return fail("GEO_RESPONSE_LENGTH_MISMATCH")
                }
                bytes
            }
        } catch (_: Exception) {
            fail("GEO_HTTPS_REQUEST_FAILED")
        } finally {
            connection?.disconnect()
        }
    }

    private fun fail(reason: String): ByteArray? {
        lastFailure = reason
        return null
    }
}
