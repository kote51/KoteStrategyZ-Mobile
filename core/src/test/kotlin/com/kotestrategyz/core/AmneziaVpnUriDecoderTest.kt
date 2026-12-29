package com.kotestrategyz.core

import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.DeflaterOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AmneziaVpnUriDecoderTest {
    private fun uri(serviceProtocol: String = "awg", apiKey: String = "test-api-key"): String {
        val json = """{"name":"Amnezia Premium","description":"Amnezia Premium","config_version":2,"api_config":{"service_type":"amnezia-premium","service_protocol":"$serviceProtocol","user_country_code":"ru"},"auth_data":{"api_key":"$apiKey"}}"""
        val jsonBytes = json.toByteArray(Charsets.UTF_8)
        val compressed = ByteArrayOutputStream().also { out ->
            val size = jsonBytes.size
            out.write(byteArrayOf(
                (size ushr 24).toByte(),
                (size ushr 16).toByte(),
                (size ushr 8).toByte(),
                size.toByte(),
            ))
            DeflaterOutputStream(out).use { it.write(jsonBytes) }
        }.toByteArray()
        return "vpn://" + Base64.getUrlEncoder().encodeToString(compressed)
    }

    @Test fun decodesPremiumAwgGatewayEnvelope() {
        val decoded = AmneziaVpnUriPayload.decodePremiumAwg(uri())
        assertEquals("amnezia-premium", decoded.serviceType)
        assertEquals("awg", decoded.serviceProtocol)
        assertEquals("ru", decoded.userCountryCode)
        assertEquals("test-api-key", decoded.apiKeyForGatewayRequest())
    }

    @Test fun redactsGatewayApiKeyFromStringRepresentation() {
        val decoded = AmneziaVpnUriPayload.decodePremiumAwg(uri(apiKey = "secret-test-value"))
        assertFalse(decoded.toString().contains("secret-test-value"))
        assertTrue(decoded.toString().contains("[REDACTED]"))
    }

    @Test fun rejectsNonAwgServiceProtocol() {
        val error = assertFailsWith<IllegalArgumentException> {
            AmneziaVpnUriPayload.decodePremiumAwg(uri(serviceProtocol = "vless"))
        }
        assertEquals("AMNEZIA_VPN_URI_PROTOCOL_UNSUPPORTED", error.message)
    }

    @Test fun rejectsMissingApiKeyWithoutEchoingPayload() {
        val error = assertFailsWith<IllegalArgumentException> {
            AmneziaVpnUriPayload.decodePremiumAwg(uri(apiKey = ""))
        }
        assertEquals("AMNEZIA_VPN_URI_API_KEY_INVALID", error.message)
        assertFalse(error.message.orEmpty().contains("test-api-key"))
    }

    @Test fun rejectsMalformedSchemeAndOversizedInput() {
        assertFailsWith<IllegalArgumentException> { AmneziaVpnUriPayload.decodePremiumAwg("https://example.test") }
        assertEquals(
            "AMNEZIA_VPN_URI_SIZE_INVALID",
            assertFailsWith<IllegalArgumentException> {
                AmneziaVpnUriPayload.decodePremiumAwg("vpn://" + "A".repeat(64 * 1024))
            }.message,
        )
    }

    @Test fun rejectsCompressedLengthMismatch() {
        val json = """{"api_config":{"service_type":"amnezia-premium","service_protocol":"awg","user_country_code":"ru"},"auth_data":{"api_key":"test-api-key"}}"""
        val jsonBytes = json.toByteArray(Charsets.UTF_8)
        val compressed = ByteArrayOutputStream().also { out ->
            val wrongSize = jsonBytes.size + 1
            out.write(byteArrayOf(
                (wrongSize ushr 24).toByte(),
                (wrongSize ushr 16).toByte(),
                (wrongSize ushr 8).toByte(),
                wrongSize.toByte(),
            ))
            DeflaterOutputStream(out).use { it.write(jsonBytes) }
        }.toByteArray()
        val error = assertFailsWith<IllegalArgumentException> {
            AmneziaVpnUriPayload.decodePremiumAwg("vpn://" + Base64.getUrlEncoder().encodeToString(compressed))
        }
        assertEquals("AMNEZIA_VPN_URI_DECOMPRESSED_SIZE_MISMATCH", error.message)
    }

    @Test fun rejectsCorruptCompressedPayload() {
        assertFailsWith<IllegalArgumentException> {
            AmneziaVpnUriPayload.decodePremiumAwg("vpn://" + Base64.getUrlEncoder().encodeToString(byteArrayOf(0, 0, 0, 0xff.toByte(), 1, 2, 3)))
        }
    }
}
