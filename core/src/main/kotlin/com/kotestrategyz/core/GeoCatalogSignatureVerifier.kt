package com.kotestrategyz.core

import java.security.PublicKey
import java.security.Signature

/**
 * Verifies the publisher signature over the exact UTF-8 payload bytes used by
 * the native catalog envelope. The caller MUST obtain [trustedPublisherKey]
 * from an app-pinned trust anchor; a key delivered beside the catalog is not trusted.
 *
 * Signature wire format: RSA PKCS#1 v1.5 with SHA-256, over
 * ASCII("KSZ-GEO-CATALOG-V1\\n") || payloadBytes.
 */
object GeoCatalogSignatureVerifier {
    private val domain = "KSZ-GEO-CATALOG-V1\\n".toByteArray(Charsets.US_ASCII)
    const val MAX_PAYLOAD_BYTES = 16 * 1024 * 1024
    const val MAX_SIGNATURE_BYTES = 16 * 1024

    fun verify(
        payloadBytes: ByteArray,
        detachedSignature: ByteArray,
        trustedPublisherKey: PublicKey?,
    ): Boolean {
        if (trustedPublisherKey == null) return false
        if (payloadBytes.isEmpty() || payloadBytes.size > MAX_PAYLOAD_BYTES) return false
        if (detachedSignature.isEmpty() || detachedSignature.size > MAX_SIGNATURE_BYTES) return false
        return try {
            Signature.getInstance("SHA256withRSA").run {
                initVerify(trustedPublisherKey)
                update(domain)
                update(payloadBytes)
                verify(detachedSignature)
            }
        } catch (_: Exception) {
            false
        }
    }
}
