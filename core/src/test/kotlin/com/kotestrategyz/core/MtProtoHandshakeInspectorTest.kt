package com.kotestrategyz.core

import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MtProtoHandshakeInspectorTest {
    private val secret = ByteArray(16) { (it * 7 + 3).toByte() }

    @Test
    fun extractsDcTransportAndSeedFromValidObfuscatedInit() {
        val packet = fixture(dc = 4, media = false, transport = MtProtoTransport.INTERMEDIATE)
        val result = MtProtoHandshakeInspector.inspect(packet, secret)

        assertEquals(4, result?.dcId)
        assertEquals(false, result?.isMedia)
        assertEquals(MtProtoTransport.INTERMEDIATE, result?.transport)
        assertContentEquals(packet.copyOfRange(8, 56), result?.encryptedKeyIvSeed)
    }

    @Test
    fun extractsNegativeMediaDcId() {
        val result = MtProtoHandshakeInspector.inspect(
            fixture(dc = 2, media = true, transport = MtProtoTransport.ABRIDGED),
            secret,
        )
        assertEquals(2, result?.dcId)
        assertEquals(true, result?.isMedia)
    }

    @Test
    fun rejectsWrongSecretInvalidLengthUnknownTransportAndDc() {
        val valid = fixture(dc = 2, media = false, transport = MtProtoTransport.ABRIDGED)
        assertNull(MtProtoHandshakeInspector.inspect(valid, ByteArray(16)))
        assertNull(MtProtoHandshakeInspector.inspect(valid.copyOf(63), secret))
        assertNull(MtProtoHandshakeInspector.inspect(valid, ByteArray(15)))
        assertNull(
            MtProtoHandshakeInspector.inspect(
                fixture(dc = 6, media = false, transport = MtProtoTransport.ABRIDGED),
                secret,
            )
        )
    }

    @Test
    fun diagnosesAllThreeObfuscatedTransportMarkersWithoutExposingBytes() {
        for (transport in MtProtoTransport.values()) {
            val diagnosis = MtProtoHandshakeInspector.diagnose(
                fixture(dc = 2, media = false, transport = transport), secret,
            )
            assertEquals(transport == MtProtoTransport.ABRIDGED, diagnosis.abridgedMarkerValid)
            assertEquals(transport == MtProtoTransport.INTERMEDIATE, diagnosis.intermediateMarkerValid)
            assertEquals(transport == MtProtoTransport.PREFERRED_PADDED_INTERMEDIATE, diagnosis.paddedIntermediateMarkerValid)
            assertTrue(diagnosis.supportedDc)
            assertEquals("recognized", diagnosis.reason)
        }
        val wrongSecret = MtProtoHandshakeInspector.diagnose(
            fixture(dc = 2, media = false, transport = MtProtoTransport.ABRIDGED), ByteArray(16),
        )
        assertFalse(wrongSecret.abridgedMarkerValid)
        assertFalse(wrongSecret.intermediateMarkerValid)
        assertFalse(wrongSecret.paddedIntermediateMarkerValid)
        assertEquals("secret_or_obfuscated_header_mismatch", wrongSecret.reason)
    }

    @Test
    fun reportsSafeFailureCategoriesWithoutExposingHandshakeOrSecret() {
        val valid = fixture(dc = 2, media = false, transport = MtProtoTransport.ABRIDGED)
        assertEquals("invalid_length", MtProtoHandshakeInspector.failureReason(valid.copyOf(63), secret))
        assertEquals("invalid_secret_length", MtProtoHandshakeInspector.failureReason(valid, ByteArray(15)))
        assertEquals("secret_or_obfuscated_header_mismatch", MtProtoHandshakeInspector.failureReason(valid, ByteArray(16)))
        assertEquals("unsupported_dc", MtProtoHandshakeInspector.failureReason(
            fixture(dc = 6, media = false, transport = MtProtoTransport.ABRIDGED), secret,
        ))
    }

    private fun fixture(dc: Int, media: Boolean, transport: MtProtoTransport): ByteArray {
        val random = Random(1000L + dc + if (media) 100 else 0)
        val chosenCipherSeed = ByteArray(48).also { random.nextBytes(it) }
        val preKey = chosenCipherSeed.copyOfRange(0, 32)
        val iv = chosenCipherSeed.copyOfRange(32, 48)
        val keyMaterial = preKey + secret
        val key = MessageDigest.getInstance("SHA-256").digest(keyMaterial)
        val cipher = Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val stream = cipher.doFinal(ByteArray(64))

        val plain = ByteArray(64).also { random.nextBytes(it) }
        for (index in 0 until 48) {
            plain[index + 8] = (chosenCipherSeed[index].toInt() xor stream[index + 8].toInt()).toByte()
        }
        transport.tag.copyInto(plain, 56)
        val signedDc = if (media) -dc else dc
        plain[60] = signedDc.toByte()
        plain[61] = (signedDc shr 8).toByte()

        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(plain)
    }
}
