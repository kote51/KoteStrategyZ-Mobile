package com.kotestrategyz.android

import android.content.Context
import com.kotestrategyz.core.GeoCatalogSignatureVerifier
import java.security.KeyFactory
import java.security.PublicKey
import java.security.spec.X509EncodedKeySpec

/**
 * Loads the publisher RSA public key from an app-packaged asset.
 *
 * The asset is part of the installed APK, not downloaded with a catalog.
 * If it is absent, malformed, or oversized, verification stays disabled.
 * Provisioning/rotating the asset requires a reviewed app release.
 */
object GeoCatalogTrustAnchor {
    private const val ASSET_NAME = "ksz-geo-catalog-publisher.der"
    private const val MAX_DER_BYTES = 16 * 1024

    @Volatile
    private var cached: PublicKey? = null

    fun publisherKey(context: Context): PublicKey? {
        cached?.let { return it }
        val encoded = runCatching {
            context.applicationContext.assets.open(ASSET_NAME).use { input ->
                val bytes = input.readNBytes(MAX_DER_BYTES + 1)
                require(bytes.isNotEmpty() && bytes.size <= MAX_DER_BYTES) {
                    "Geo catalog trust anchor missing or oversized."
                }
                bytes
            }
        }.getOrNull() ?: return null

        val parsed = runCatching {
            KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(encoded))
                .also { require(it.algorithm.equals("RSA", ignoreCase = true)) }
        }.getOrNull() ?: return null

        synchronized(this) {
            if (cached == null) cached = parsed
            return cached
        }
    }

    fun verify(
        context: Context,
        payloadBytes: ByteArray,
        detachedSignature: ByteArray,
    ): Boolean = GeoCatalogSignatureVerifier.verify(
        payloadBytes = payloadBytes,
        detachedSignature = detachedSignature,
        trustedPublisherKey = publisherKey(context),
    )
}
