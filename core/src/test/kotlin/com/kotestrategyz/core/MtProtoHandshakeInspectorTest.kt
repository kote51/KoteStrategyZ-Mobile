package com.kotestrategyz.core

import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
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


    @Test
    fun classifiesVisibleTlsClientHelloSeparatelyFromObfuscated2SecretMismatch() {
        val tlsClientHelloPrefix = byteArrayOf(
            0x16, 0x03, 0x01, 0x00, 0x80.toByte(), 0x01,
        )
        val handshake = ByteArray(MtProtoHandshakeInspector.HANDSHAKE_SIZE)
        tlsClientHelloPrefix.copyInto(handshake)

        val diagnosis = MtProtoHandshakeInspector.diagnose(handshake, secret)
        assertFalse(diagnosis.abridgedMarkerValid)
        assertFalse(diagnosis.intermediateMarkerValid)
        assertFalse(diagnosis.paddedIntermediateMarkerValid)
        assertEquals("tls_clienthello_on_obfuscated2_listener", diagnosis.reason)
        assertEquals(diagnosis.reason, MtProtoHandshakeInspector.failureReason(handshake, secret))
        assertNull(MtProtoHandshakeInspector.inspect(handshake, secret))
    }

    @Test
    fun acceptsTwoHundredConcurrentObfuscated2HandshakesWithOneSharedSecret() {
        val workers = 200
        val pool = Executors.newFixedThreadPool(workers)
        val ready = CountDownLatch(workers)
        val start = CountDownLatch(1)
        val done = CountDownLatch(workers)
        val failures = java.util.concurrent.ConcurrentLinkedQueue<String>()
        repeat(workers) { index ->
            pool.execute {
                ready.countDown()
                try {
                    check(start.await(10, TimeUnit.SECONDS))
                    val transport = MtProtoTransport.values()[index % MtProtoTransport.values().size]
                    val packet = MtProtoProbeHandshake.create(secret, 2, transport)
                    val parsed = MtProtoHandshakeInspector.inspect(packet, secret)
                    if (parsed == null || parsed.dcId != 2 || parsed.transport != transport) {
                        failures.add("handshake-$index")
                    } else if (MtProtoCryptoSession.create(packet, secret) == null) {
                        failures.add("crypto-$index")
                    }
                } catch (failure: Throwable) {
                    failures.add("worker-$index:" + failure.javaClass.simpleName)
                } finally { done.countDown() }
            }
        }
        assertTrue(ready.await(10, TimeUnit.SECONDS), "All 200 workers must be ready")
        start.countDown()
        assertTrue(done.await(30, TimeUnit.SECONDS), "All 200 handshakes must complete")
        pool.shutdownNow()
        assertTrue(failures.isEmpty(), "Concurrent handshake failures: " + failures.joinToString())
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
