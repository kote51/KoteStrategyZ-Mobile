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

    /** Returns a non-secret diagnostic category when an incoming init is rejected. */
    fun failureReason(handshake: ByteArray, secret: ByteArray): String {
        if (handshake.size != HANDSHAKE_SIZE) return "invalid_length"
        if (secret.size != SECRET_SIZE) return "invalid_secret_length"
        return runCatching {
            val seed = handshake.copyOfRange(SEED_OFFSET, PROTOCOL_OFFSET)
            val preKey = seed.copyOfRange(0, 32)
            val iv = seed.copyOfRange(32, 48)
            val keyMaterial = ByteArray(preKey.size + secret.size)
            preKey.copyInto(keyMaterial)
            secret.copyInto(keyMaterial, preKey.size)
            val key = MessageDigest.getInstance("SHA-256").digest(keyMaterial)
            val cipher = Cipher.getInstance("AES/CTR/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            val decoded = cipher.doFinal(handshake)
            val tag = decoded.copyOfRange(PROTOCOL_OFFSET, PROTOCOL_OFFSET + 4)
            if (MtProtoTransport.values().none { it.tag.contentEquals(tag) }) {
                return@runCatching "secret_or_header_mismatch"
            }
            val signedDc = ByteBuffer.wrap(decoded, DC_OFFSET, 2)
                .order(ByteOrder.LITTLE_ENDIAN).short.toInt()
            val dcId = kotlin.math.abs(signedDc)
            if (dcId !in 1..5 && dcId != 203) return@runCatching "unsupported_dc"
            "unknown"
        }.getOrElse { "decrypt_or_header_error" }
    }

    fun inspect(handshake: ByteArray, secret: ByteArray): MtProtoInit? {
        if (handshake.size != HANDSHAKE_SIZE || secret.size != SECRET_SIZE) return null

        return runCatching {
            val seed = handshake.copyOfRange(SEED_OFFSET, PROTOCOL_OFFSET)
            val preKey = seed.copyOfRange(0, 32)
            val iv = seed.copyOfRange(32, 48)
            val keyMaterial = ByteArray(preKey.size + secret.size)
            preKey.copyInto(keyMaterial)
            secret.copyInto(keyMaterial, preKey.size)
            val key = MessageDigest.getInstance("SHA-256").digest(keyMaterial)

            val cipher = Cipher.getInstance("AES/CTR/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(key, "AES"),
                IvParameterSpec(iv),
            )
            val decoded = cipher.doFinal(handshake)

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
                encryptedKeyIvSeed = seed,
            )
        }.getOrNull()
    }
}
