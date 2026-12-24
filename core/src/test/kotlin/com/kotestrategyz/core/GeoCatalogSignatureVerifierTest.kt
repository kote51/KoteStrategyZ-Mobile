package com.kotestrategyz.core

import java.security.KeyPairGenerator
import java.security.Signature
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class GeoCatalogSignatureVerifierTest {
    private val domain = "KSZ-GEO-CATALOG-V1\n".toByteArray(Charsets.US_ASCII)

    private fun sign(payload: ByteArray, privateKey: java.security.PrivateKey): ByteArray =
        Signature.getInstance("SHA256withRSA").run {
            initSign(privateKey)
            update(domain)
            update(payload)
            sign()
        }

    @Test
    fun parsesOnlyWellFormedRsaTrustAnchorsOfAtLeast2048Bits() {
        val valid = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val weak = KeyPairGenerator.getInstance("RSA").apply { initialize(1024) }.generateKeyPair()

        assertNotNull(GeoCatalogSignatureVerifier.parseTrustedRsaPublicKey(valid.public.encoded))
        assertNull(GeoCatalogSignatureVerifier.parseTrustedRsaPublicKey(weak.public.encoded))
        assertNull(GeoCatalogSignatureVerifier.parseTrustedRsaPublicKey(byteArrayOf(1, 2, 3)))
        assertNull(GeoCatalogSignatureVerifier.parseTrustedRsaPublicKey(null))
        assertNull(GeoCatalogSignatureVerifier.parseTrustedRsaPublicKey(
            ByteArray(GeoCatalogSignatureVerifier.MAX_TRUST_ANCHOR_BYTES + 1),
        ))
    }

    @Test
    fun acceptsSignatureFromPinnedPublisherKey() {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val payload = """{"revision":"test","geo_ip":[],"geo_site":[]}""".toByteArray()
        assertTrue(GeoCatalogSignatureVerifier.verify(payload, sign(payload, pair.private), pair.public))
    }

    @Test
    fun rejectsModifiedPayload() {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val payload = """{"revision":"trusted"}""".toByteArray()
        val signature = sign(payload, pair.private)
        assertFalse(GeoCatalogSignatureVerifier.verify("""{"revision":"tampered"}""".toByteArray(), signature, pair.public))
    }

    @Test
    fun rejectsSignatureFromDifferentPublisher() {
        val trusted = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val attacker = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val payload = """{"revision":"test"}""".toByteArray()
        assertFalse(GeoCatalogSignatureVerifier.verify(payload, sign(payload, attacker.private), trusted.public))
    }

    @Test
    fun failsClosedWithoutTrustedKeyAndForOversizedPayload() {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val payload = byteArrayOf(1, 2, 3)
        val signature = sign(payload, pair.private)
        assertFalse(GeoCatalogSignatureVerifier.verify(payload, signature, null))
        assertFalse(GeoCatalogSignatureVerifier.verify(
            ByteArray(GeoCatalogSignatureVerifier.MAX_PAYLOAD_BYTES + 1),
            signature,
            pair.public,
        ))
    }
}
