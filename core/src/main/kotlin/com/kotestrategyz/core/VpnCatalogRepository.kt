package com.kotestrategyz.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

/** Injectable boundary so repository logic can be tested without real network access. */
fun interface VpnCatalogTransport {
    fun get(url: String, maxBytes: Int): ByteArray
}

/**
 * HTTPS-only transport. Redirects are rejected rather than followed so a trusted source
 * cannot silently redirect a request to an unrelated host or downgrade its transport.
 */
class HttpsVpnCatalogTransport(
    private val connectTimeoutMs: Int = 8_000,
    private val readTimeoutMs: Int = 10_000,
) : VpnCatalogTransport {
    override fun get(url: String, maxBytes: Int): ByteArray {
        require(maxBytes in 1..MAX_RESPONSE_BYTES) { "Invalid response size limit." }
        val uri = URI(url)
        require(uri.scheme.equals("https", true) && !uri.host.isNullOrBlank()) { "Only HTTPS URLs are allowed." }
        require(uri.userInfo == null && uri.fragment == null) { "URL must not contain credentials or a fragment." }

        val connection = (URL(url).openConnection() as? HttpsURLConnection)
            ?: throw IllegalArgumentException("URL is not an HTTPS connection.")
        connection.instanceFollowRedirects = false
        connection.connectTimeout = connectTimeoutMs
        connection.readTimeout = readTimeoutMs
        connection.useCaches = false
        connection.requestMethod = "GET"
        connection.setRequestProperty("Accept", "application/json, text/plain;q=0.9, */*;q=0.1")
        try {
            val status = connection.responseCode
            if (status in 300..399) throw IllegalStateException("Redirects are not accepted for catalog downloads.")
            if (status != HttpsURLConnection.HTTP_OK) throw IllegalStateException("Remote server returned HTTP $status.")
            val declared = connection.contentLengthLong
            if (declared > maxBytes) throw IllegalStateException("Remote response exceeds the size limit.")
            return connection.inputStream.use { readBounded(it, maxBytes) }
        } finally {
            connection.disconnect()
        }
    }

    companion object { const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024 }

    private fun readBounded(input: java.io.InputStream, maxBytes: Int): ByteArray {
        val output = ByteArrayOutputStream(minOf(maxBytes, 8 * 1024))
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            if (total > maxBytes) throw IllegalStateException("Remote response exceeds the size limit.")
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }
}

data class VpnCatalogLoadResult(
    val entries: List<VpnCatalogEntry> = emptyList(),
    val error: String? = null,
    val failureKind: OperationFailureKind? = null,
) {
    val isSuccess: Boolean get() = error == null
}

data class VpnConfigDownloadResult(
    /** Contains private key material. Keep in memory only until encrypted persistence completes. */
    val configText: String? = null,
    val summary: VpnConfigSummary? = null,
    val error: String? = null,
) {
    val isSuccess: Boolean get() = configText != null && summary != null && error == null
}

/**
 * Convert a catalog result to UI-safe operation state. Raw exception text remains
 * available only to existing diagnostic callers; it is never copied into the snapshot.
 * The last verified catalog remains visible when a refresh fails.
 */
fun VpnCatalogLoadResult.toOperationSnapshot(
    previous: OperationSnapshot<List<VpnCatalogEntry>>,
    generation: Long,
    nowEpochMs: Long,
): OperationSnapshot<List<VpnCatalogEntry>> {
    val loading = previous.begin(generation, nowEpochMs)
    return if (isSuccess) {
        loading.succeed(entries.toList(), nowEpochMs)
    } else {
        val kind = failureKind ?: OperationFailureKind.SERVICE_UNAVAILABLE
        loading.fail(
            kind = kind,
            safeMessageKey = when (kind) {
                OperationFailureKind.OFFLINE -> "catalog.network_offline"
                OperationFailureKind.TIMEOUT -> "catalog.request_timeout"
                OperationFailureKind.VALIDATION -> "catalog.invalid_manifest"
                OperationFailureKind.INTEGRITY -> "catalog.integrity_failed"
                OperationFailureKind.SERVICE_UNAVAILABLE -> "catalog.service_unavailable"
                OperationFailureKind.INTERNAL -> "catalog.load_failed"
            },
            canRetry = kind == OperationFailureKind.OFFLINE ||
                kind == OperationFailureKind.SERVICE_UNAVAILABLE ||
                kind == OperationFailureKind.TIMEOUT,
            nowEpochMs = nowEpochMs,
        )
    }
}

private fun classifyCatalogFailure(error: Throwable): OperationFailureKind = when (error) {
    is SocketTimeoutException -> OperationFailureKind.TIMEOUT
    is UnknownHostException -> OperationFailureKind.OFFLINE
    is ConnectException -> OperationFailureKind.SERVICE_UNAVAILABLE
    is SecurityException -> OperationFailureKind.INTEGRITY
    is IllegalArgumentException -> OperationFailureKind.VALIDATION
    is IOException -> OperationFailureKind.SERVICE_UNAVAILABLE
    else -> OperationFailureKind.INTERNAL
}

/**
 * Read-only catalog repository. It validates metadata, bounds all responses, verifies
 * config digests and parses configs before returning them. It never logs config contents.
 */
class VpnCatalogRepository(
    private val transport: VpnCatalogTransport = HttpsVpnCatalogTransport(),
) {
    fun load(source: VpnCatalogSource): VpnCatalogLoadResult = runCatching {
        require(source.id.matches(Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$"))) { "Invalid source ID." }
        require(source.name.isNotBlank() && source.name.length <= 100) { "Invalid source name." }
        require(source.maintainer.isNotBlank() && source.maintainer.length <= 100) { "Invalid source maintainer." }
        require(source.license.isNotBlank() && source.license.length <= 80) { "Invalid source license." }
        require(VpnCatalogValidator.isHttpsUrl(source.manifestUrl)) { "Manifest URL must use HTTPS." }
        val bytes = transport.get(source.manifestUrl, MAX_MANIFEST_BYTES)
        val decoded = VpnCatalogManifestDecoder.decode(bytes.toString(Charsets.UTF_8))
        check(decoded.isValid) { decoded.errors.joinToString("; ") }
        decoded.entries
    }.fold(
        onSuccess = { VpnCatalogLoadResult(entries = it) },
        onFailure = {
            VpnCatalogLoadResult(
                error = it.message ?: "Catalog could not be loaded.",
                failureKind = classifyCatalogFailure(it),
            )
        },
    )

    fun download(entry: VpnCatalogEntry): VpnConfigDownloadResult = runCatching {
        require(VpnCatalogValidator.validate(listOf(entry)).isValid) { "Catalog entry failed validation." }
        val expected = entry.sha256 ?: throw IllegalArgumentException("Config has no trusted SHA-256 digest.")
        val bytes = transport.get(entry.configUrl, MAX_CONFIG_BYTES)
        val actual = sha256(bytes)
        require(actual.equals(expected, ignoreCase = true)) { "Config SHA-256 does not match the catalog." }
        val config = bytes.toString(Charsets.UTF_8)
        val parsed = VpnConfigParser.parse(config)
        check(parsed.isValid) { parsed.errors.joinToString("; ") }
        val summary = requireNotNull(parsed.summary)
        require(summary.protocol == entry.protocol) { "Config protocol does not match the catalog entry." }
        config to summary
    }.fold(
        onSuccess = { VpnConfigDownloadResult(configText = it.first, summary = it.second) },
        onFailure = { VpnConfigDownloadResult(error = it.message ?: "Config download failed.") },
    )

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        const val MAX_MANIFEST_BYTES = 512 * 1024
        const val MAX_CONFIG_BYTES = 256 * 1024
    }
}
