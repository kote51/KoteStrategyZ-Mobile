package com.kotestrategyz.android

import android.content.Context
import com.kotestrategyz.core.GeoCatalogSignatureVerifier
import java.security.PublicKey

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
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > MAX_DER_BYTES) {
                        throw IllegalArgumentException("Geo catalog trust anchor oversized.")
                    }
                    output.write(buffer, 0, count)
                }
                output.toByteArray().also {
                    require(it.isNotEmpty()) { "Geo catalog trust anchor missing." }
                }
            }
        }.getOrNull() ?: return null

        val parsed = GeoCatalogSignatureVerifier.parseTrustedRsaPublicKey(encoded) ?: return null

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
