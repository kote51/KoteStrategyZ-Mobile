package com.kotestrategyz.android

import com.kotestrategyz.core.MtProtoTransport
import java.net.IDN

/**
 * User-supplied upstream MTProxy. Credentials are persisted only by
 * MtProxyEndpointStore; this model must never be logged or serialized to events.
 */
data class MtProxyEndpoint(
    val host: String,
    val port: Int,
    val secretHex: String,
) {
    init {
        require(host.isNotBlank() && host.length <= 253) { "MTProxy host is invalid" }
        require(host.none { it.isWhitespace() || it == '/' || it == '@' || it == '?' || it == '#' }) {
            "Enter a hostname or IPv4 address, not a URL"
        }
        val ascii = IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES)
        require(ascii.split('.').all { it.isNotEmpty() && it.length <= 63 }) { "MTProxy hostname is invalid" }
        require(port in 1..65535) { "MTProxy port must be between 1 and 65535" }
        require(secretHex.matches(Regex("(?i)([0-9a-f]{32}|dd[0-9a-f]{32})"))) {
            "MTProxy secret must be 32 hex characters, optionally prefixed with dd"
        }
    }

    val normalizedHost: String get() = IDN.toASCII(host, IDN.USE_STD3_ASCII_RULES).lowercase()
    val normalizedSecret: String get() = secretHex.lowercase()
    val forcesPaddedIntermediate: Boolean get() = normalizedSecret.startsWith("dd")

    fun secretBytes(): ByteArray = ByteArray(normalizedSecret.length / 2) { index ->
        normalizedSecret.substring(index * 2, index * 2 + 2).toInt(16).toByte()
    }

    fun isTransportCompatible(localTransport: MtProtoTransport): Boolean =
        !forcesPaddedIntermediate || localTransport == MtProtoTransport.PREFERRED_PADDED_INTERMEDIATE
}
