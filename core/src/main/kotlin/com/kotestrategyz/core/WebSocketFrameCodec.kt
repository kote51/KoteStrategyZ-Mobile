package com.kotestrategyz.core

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom

data class WebSocketCloseFrame(val code: Int?, val reason: String, val afterBytes: Long)

/**
 * Small bounded RFC 6455 binary-frame codec for the MTProto WebSocket relay.
 * Client-to-server frames are masked; server frames are normally unmasked.
 */
class WebSocketFrameCodec(
    private val maxMessageBytes: Int = 16 * 1024 * 1024,
    private val random: SecureRandom = SecureRandom(),
) {
    private val fragments = ByteArrayOutputStream()
    private var fragmentedMessage = false
    var lastCloseFrame: WebSocketCloseFrame? = null
        private set
    var receivedDataBytes: Long = 0L
        private set

    init {
        require(maxMessageBytes > 0)
    }

    fun encodeClientBinary(payload: ByteArray): ByteArray =
        encodeClientFrame(OP_BINARY, payload)

    fun encodeClientClose(): ByteArray = encodeClientFrame(OP_CLOSE, ByteArray(0))

    fun readMessage(input: InputStream, output: OutputStream): ByteArray? {
        val data = DataInputStream(input)
        while (true) {
            val first = data.readUnsignedByte()
            val second = data.readUnsignedByte()
            val fin = first and 0x80 != 0
            if (first and 0x70 != 0) throw IllegalArgumentException("Unsupported WebSocket RSV bits")
            val opcode = first and 0x0f
            val masked = second and 0x80 != 0
            var length = (second and 0x7f).toLong()
            when (length) {
                126L -> length = data.readUnsignedShort().toLong()
                127L -> {
                    length = data.readLong()
                    if (length < 0) throw IllegalArgumentException("Invalid WebSocket 64-bit length")
                }
            }
            if (length > maxMessageBytes) throw IllegalArgumentException("WebSocket frame too large")
            val control = opcode and 0x08 != 0
            if (control && (!fin || length > 125)) {
                throw IllegalArgumentException("Invalid WebSocket control frame")
            }

            val mask = if (masked) ByteArray(4).also(data::readFully) else null
            val payload = ByteArray(length.toInt()).also(data::readFully)
            if (mask != null) {
                for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
            }

            when (opcode) {
                OP_CLOSE -> {
                    val code = if (payload.size >= 2) {
                        ByteBuffer.wrap(payload, 0, 2).order(ByteOrder.BIG_ENDIAN).short.toInt() and 0xffff
                    } else null
                    val reason = if (payload.size > 2) {
                        String(payload, 2, payload.size - 2, Charsets.UTF_8).take(120)
                    } else ""
                    lastCloseFrame = WebSocketCloseFrame(code, reason, receivedDataBytes)
                    runCatching {
                        output.write(encodeClientFrame(OP_CLOSE, payload.copyOfRange(0, minOf(2, payload.size))))
                        output.flush()
                    }
                    fragments.reset()
                    fragmentedMessage = false
                    return null
                }
                OP_PING -> {
                    output.write(encodeClientFrame(OP_PONG, payload))
                    output.flush()
                }
                OP_PONG -> Unit
                OP_BINARY, OP_TEXT -> {
                    receivedDataBytes += payload.size
                    if (fragmentedMessage) throw IllegalArgumentException("New WebSocket message before continuation completed")
                    if (fin) return payload
                    fragmentedMessage = true
                    fragments.write(payload)
                    ensureFragmentLimit()
                }
                OP_CONTINUATION -> {
                    receivedDataBytes += payload.size
                    if (!fragmentedMessage) throw IllegalArgumentException("Unexpected WebSocket continuation")
                    fragments.write(payload)
                    ensureFragmentLimit()
                    if (fin) {
                        val message = fragments.toByteArray()
                        fragments.reset()
                        fragmentedMessage = false
                        return message
                    }
                }
                else -> throw IllegalArgumentException("Unsupported WebSocket opcode: $opcode")
            }
        }
    }

    private fun ensureFragmentLimit() {
        if (fragments.size() > maxMessageBytes) {
            fragments.reset()
            fragmentedMessage = false
            throw IllegalArgumentException("WebSocket message too large")
        }
    }

    private fun encodeClientFrame(opcode: Int, payload: ByteArray): ByteArray {
        require(opcode in 0..15)
        require(payload.size <= maxMessageBytes)
        if (opcode and 0x08 != 0) require(payload.size <= 125)
        val mask = ByteArray(4).also(random::nextBytes)
        val length = payload.size
        val headerSize = when {
            length < 126 -> 2
            length < 65536 -> 4
            else -> 10
        }
        val result = ByteArray(headerSize + 4 + length)
        result[0] = (0x80 or opcode).toByte()
        when (headerSize) {
            2 -> result[1] = (0x80 or length).toByte()
            4 -> {
                result[1] = (0x80 or 126).toByte()
                result[2] = (length ushr 8).toByte()
                result[3] = length.toByte()
            }
            else -> {
                result[1] = (0x80 or 127).toByte()
                for (i in 0 until 8) result[2 + i] = (length.toLong() ushr (56 - i * 8)).toByte()
            }
        }
        mask.copyInto(result, headerSize)
        for (i in payload.indices) {
            result[headerSize + 4 + i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
        }
        return result
    }

    companion object {
        private const val OP_CONTINUATION = 0x0
        private const val OP_TEXT = 0x1
        private const val OP_BINARY = 0x2
        private const val OP_CLOSE = 0x8
        private const val OP_PING = 0x9
        private const val OP_PONG = 0xa
    }
}
