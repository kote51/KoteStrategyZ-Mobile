package com.kotestrategyz.core

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.InflaterInputStream

/**
 * Decodes the outer Amnezia vpn:// envelope without making a network request.
 *
 * Premium V2 links carry a Gateway API credential, not an AWG .conf. The API key
 * is deliberately kept out of toString() and all parser error messages.
 */
class AmneziaVpnUriPayload private constructor(
    val serviceType: String,
    val serviceProtocol: String,
    val userCountryCode: String,
    private val gatewayApiKey: String,
) {
    fun apiKeyForGatewayRequest(): String = gatewayApiKey

    override fun toString(): String =
        "AmneziaVpnUriPayload(serviceType=$serviceType, serviceProtocol=$serviceProtocol, " +
            "userCountryCode=$userCountryCode, gatewayApiKey=[REDACTED])"

    companion object {
        private const val PREFIX = "vpn://"
        private const val MAX_URI_CHARS = 64 * 1024
        private const val MAX_DECODED_BYTES = 4 * 1024 * 1024
        private const val MAX_API_KEY_CHARS = 1024
        // Amnezia signs Premium vpn:// envelopes with 000000ff, followed by zlib data.
        private val PREMIUM_SIGNATURE = byteArrayOf(0, 0, 0, 0xff.toByte())

        /**
         * Accepts the Amnezia Premium V2 AWG subscription envelope only.
         * The caller must pass the returned key to the official Gateway transport;
         * this method never performs network I/O or creates a tunnel profile.
         */
        fun decodePremiumAwg(uri: String): AmneziaVpnUriPayload {
            val normalized = uri.trim()
            require(normalized.length in (PREFIX.length + 8)..MAX_URI_CHARS) { "AMNEZIA_VPN_URI_SIZE_INVALID" }
            require(normalized.startsWith(PREFIX, ignoreCase = false)) { "AMNEZIA_VPN_URI_SCHEME_INVALID" }

            val encoded = normalized.substring(PREFIX.length)
            val bytes = try {
                Base64.getUrlDecoder().decode(encoded)
            } catch (_: IllegalArgumentException) {
                try {
                    Base64.getDecoder().decode(encoded)
                } catch (_: IllegalArgumentException) {
                    throw IllegalArgumentException("AMNEZIA_VPN_URI_BASE64_INVALID")
                }
            }
            require(bytes.isNotEmpty() && bytes.size <= MAX_DECODED_BYTES) { "AMNEZIA_VPN_URI_PAYLOAD_SIZE_INVALID" }

            val jsonBytes = when {
                bytes.startsWith(PREMIUM_SIGNATURE) -> inflateBounded(bytes, 4)
                bytes.size > 6 && bytes[4] == 0x78.toByte() -> inflateQCompress(bytes)
                else -> inflateBoundedOrRaw(bytes)
            }
            require(jsonBytes.isNotEmpty() && jsonBytes.size <= MAX_DECODED_BYTES) {
                "AMNEZIA_VPN_URI_DECOMPRESSED_SIZE_INVALID"
            }

            val root = try {
                JsonParser.parseString(jsonBytes.toString(Charsets.UTF_8)).asJsonObject
            } catch (_: Exception) {
                throw IllegalArgumentException("AMNEZIA_VPN_URI_JSON_INVALID")
            }

            val apiConfig = root.objectOrNull("api_config")
                ?: throw IllegalArgumentException("AMNEZIA_VPN_URI_API_CONFIG_MISSING")
            val authData = root.objectOrNull("auth_data")
                ?: throw IllegalArgumentException("AMNEZIA_VPN_URI_AUTH_DATA_MISSING")
            val serviceType = apiConfig.stringOrEmpty("service_type")
            val serviceProtocol = apiConfig.stringOrEmpty("service_protocol")
            val country = apiConfig.stringOrEmpty("user_country_code")
            val apiKey = authData.stringOrEmpty("api_key")

            require(serviceType == "amnezia-premium") { "AMNEZIA_VPN_URI_SERVICE_UNSUPPORTED" }
            require(serviceProtocol == "awg") { "AMNEZIA_VPN_URI_PROTOCOL_UNSUPPORTED" }
            require(country.matches(Regex("(?i)^[a-z]{2}$"))) { "AMNEZIA_VPN_URI_COUNTRY_INVALID" }
            require(apiKey.isNotBlank() && apiKey.length <= MAX_API_KEY_CHARS) {
                "AMNEZIA_VPN_URI_API_KEY_INVALID"
            }

            return AmneziaVpnUriPayload(serviceType, serviceProtocol, country.lowercase(), apiKey)
        }

        private fun inflateBoundedOrRaw(bytes: ByteArray): ByteArray {
            val inflated = runCatching { inflateBounded(bytes, 0) }.getOrNull()
            if (inflated != null) return inflated
            return bytes
        }

        /** qCompress stores the uncompressed byte count in a four-byte big-endian prefix. */
        private fun inflateQCompress(bytes: ByteArray): ByteArray {
            require(bytes.size > 6) { "AMNEZIA_VPN_URI_COMPRESSED_PAYLOAD_INVALID" }
            val declaredSize = ((bytes[0].toLong() and 0xffL) shl 24) or
                ((bytes[1].toLong() and 0xffL) shl 16) or
                ((bytes[2].toLong() and 0xffL) shl 8) or
                (bytes[3].toLong() and 0xffL)
            require(declaredSize in 1..MAX_DECODED_BYTES.toLong()) {
                "AMNEZIA_VPN_URI_DECOMPRESSED_SIZE_INVALID"
            }
            val inflated = inflateBounded(bytes, 4)
            require(inflated.size.toLong() == declaredSize) {
                "AMNEZIA_VPN_URI_DECOMPRESSED_SIZE_MISMATCH"
            }
            return inflated
        }

        private fun inflateBounded(bytes: ByteArray, offset: Int): ByteArray {
            require(offset in 0 until bytes.size) { "AMNEZIA_VPN_URI_COMPRESSED_PAYLOAD_INVALID" }
            val output = ByteArrayOutputStream()
            try {
                InflaterInputStream(ByteArrayInputStream(bytes, offset, bytes.size - offset)).use { input ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        require(output.size() + count <= MAX_DECODED_BYTES) {
                            "AMNEZIA_VPN_URI_DECOMPRESSED_SIZE_INVALID"
                        }
                        output.write(buffer, 0, count)
                    }
                }
            } catch (_: IllegalArgumentException) {
                throw IllegalArgumentException("AMNEZIA_VPN_URI_COMPRESSED_PAYLOAD_INVALID")
            } catch (_: Exception) {
                throw IllegalArgumentException("AMNEZIA_VPN_URI_COMPRESSED_PAYLOAD_INVALID")
            }
            return output.toByteArray()
        }

        private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
            size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

        private fun JsonObject.objectOrNull(name: String): JsonObject? =
            get(name)?.takeIf { it.isJsonObject }?.asJsonObject

        private fun JsonObject.stringOrEmpty(name: String): String =
            get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString.orEmpty()
    }
}
