package com.kotestrategyz.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

enum class MtProtoTransport(val tag: ByteArray) {
    ABRIDGED(byteArrayOf(0xef.toByte(), 0xef.toByte(), 0xef.toByte(), 0xef.toByte())),
    INTERMEDIATE(byteArrayOf(0xee.toByte(), 0xee.toByte(), 0xee.toByte(), 0xee.toByte())),
    PREFERRED_PADDED_INTERMEDIATE(byteArrayOf(0xdd.toByte(), 0xdd.toByte(), 0xdd.toByte(), 0xdd.toByte()))
}

data class MtProtoInit(
    val dcId: Int,
    val isMedia: Boolean,
    val transport: MtProtoTransport,
    /** The encrypted handshake seed bytes used to derive both relay directions. */
    val encryptedKeyIvSeed: ByteArray,
)

data class MtProtoHandshakeDiagnosis(
    val abridgedMarkerValid: Boolean,
    val intermediateMarkerValid: Boolean,
    val paddedIntermediateMarkerValid: Boolean,
    val supportedDc: Boolean,
    val reason: String,
)

/**
 * Bounded parser for the 64-byte obfuscated MTProto proxy init used by
 * Flowseal/tg-ws-proxy. This only inspects the initial handshake; it does not
 * open a proxy listener or relay MTProto traffic.
 */
object MtProtoHandshakeInspector {
    const val HANDSHAKE_SIZE = 64
    const val SECRET_SIZE = 16
    private const val SEED_OFFSET = 8
    private const val PROTOCOL_OFFSET = 56
    private const val DC_OFFSET = 60

    /**
     * Classifies the decrypted protocol marker without exposing decrypted bytes,
     * key material, IVs, or the configured secret. All three marker checks share
     * the same Obfuscated2 decryption; transport framing is identified by the
     * four-byte marker, not by guessing from ciphertext.
     */
    fun diagnose(handshake: ByteArray, secret: ByteArray): MtProtoHandshakeDiagnosis {
        if (handshake.size != HANDSHAKE_SIZE) {
            return MtProtoHandshakeDiagnosis(false, false, false, false, "invalid_length")
        }
        if (secret.size != SECRET_SIZE) {
            return MtProtoHandshakeDiagnosis(false, false, false, false, "invalid_secret_length")
        }
        // TLS camouflage starts with a visible TLS record, not an encrypted
        // Obfuscated2 header. Classify it separately; this listener currently
        // accepts classic Obfuscated2 only and must not mislabel it as a bad key.
        if (looksLikeTlsClientHello(handshake)) {
            return MtProtoHandshakeDiagnosis(false, false, false, false, "tls_clienthello_on_obfuscated2_listener")
        }
        return runCatching {
            val decoded = decryptHeader(handshake, secret)
            val marker = decoded.copyOfRange(PROTOCOL_OFFSET, PROTOCOL_OFFSET + 4)
            val abridged = marker.contentEquals(MtProtoTransport.ABRIDGED.tag)
            val intermediate = marker.contentEquals(MtProtoTransport.INTERMEDIATE.tag)
            val padded = marker.contentEquals(MtProtoTransport.PREFERRED_PADDED_INTERMEDIATE.tag)
            val signedDc = ByteBuffer.wrap(decoded, DC_OFFSET, 2)
                .order(ByteOrder.LITTLE_ENDIAN).short.toInt()
            val dcId = kotlin.math.abs(signedDc)
            val supportedDc = dcId in 1..5 || dcId == 203
            val reason = when {
                !abridged && !intermediate && !padded -> "secret_or_obfuscated_header_mismatch"
                !supportedDc -> "unsupported_dc"
                else -> "recognized"
            }
            MtProtoHandshakeDiagnosis(abridged, intermediate, padded, supportedDc, reason)
        }.getOrElse {
            MtProtoHandshakeDiagnosis(false, false, false, false, "decrypt_or_header_error")
        }
    }

    /** Returns a non-secret diagnostic category when an incoming init is rejected. */
    fun failureReason(handshake: ByteArray, secret: ByteArray): String =
        diagnose(handshake, secret).reason

    private fun looksLikeTlsClientHello(bytes: ByteArray): Boolean {
        if (bytes.size < 6) return false
        val contentType = bytes[0].toInt() and 0xff
        val majorVersion = bytes[1].toInt() and 0xff
        val minorVersion = bytes[2].toInt() and 0xff
        val handshakeType = bytes[5].toInt() and 0xff
        return contentType == 0x16 &&
            majorVersion == 0x03 &&
            minorVersion in 0x00..0x04 &&
            handshakeType == 0x01
    }

    private fun decryptHeader(handshake: ByteArray, secret: ByteArray): ByteArray {
        val seed = handshake.copyOfRange(SEED_OFFSET, PROTOCOL_OFFSET)
        val preKey = seed.copyOfRange(0, 32)
        val iv = seed.copyOfRange(32, 48)
        val keyMaterial = ByteArray(preKey.size + secret.size)
        preKey.copyInto(keyMaterial)
        secret.copyInto(keyMaterial, preKey.size)
        val key = MessageDigest.getInstance("SHA-256").digest(keyMaterial)
        return Cipher.getInstance("AES/CTR/NoPadding").run {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            doFinal(handshake)
        }
    }

    fun inspect(handshake: ByteArray, secret: ByteArray): MtProtoInit? {
        if (handshake.size != HANDSHAKE_SIZE || secret.size != SECRET_SIZE) return null
        // TLS camouflage begins with a TLS record and is not an Obfuscated2
        // 64-byte init. Reject it before attempting AES header decryption.
        if (looksLikeTlsClientHello(handshake)) return null

        return runCatching {
            val decoded = decryptHeader(handshake, secret)
            val tag = decoded.copyOfRange(PROTOCOL_OFFSET, PROTOCOL_OFFSET + 4)
            val transport = MtProtoTransport.values().firstOrNull { it.tag.contentEquals(tag) }
                ?: return null

            val signedDc = ByteBuffer.wrap(decoded, DC_OFFSET, 2)
                .order(ByteOrder.LITTLE_ENDIAN)
                .short.toInt()
            val dcId = kotlin.math.abs(signedDc)
            if (dcId !in 1..5 && dcId != 203) return null

            MtProtoInit(
                dcId = dcId,
                isMedia = signedDc < 0,
                transport = transport,
                encryptedKeyIvSeed = handshake.copyOfRange(SEED_OFFSET, PROTOCOL_OFFSET),
            )
        }.getOrNull()
    }
}
