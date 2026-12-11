package com.kotestrategyz.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNull
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith

class WebSocketFrameCodecTest {
    @Test
    fun encodesMaskedClientFramesAtAllLengthBoundaries() {
        for (size in listOf(1, 125, 126, 512, 65535, 65536)) {
            val payload = ByteArray(size) { (it * 13).toByte() }
            val frame = WebSocketFrameCodec(random = SecureRandom(byteArrayOf(1, 2, 3))).encodeClientBinary(payload)
            assertTrue(frame[0].toInt() and 0xff == 0x82)
            assertTrue(frame[1].toInt() and 0x80 != 0)
            val maskOffset = when {
                size < 126 -> 2
                size < 65536 -> 4
                else -> 10
            }
            val mask = frame.copyOfRange(maskOffset, maskOffset + 4)
            val decoded = ByteArray(size) { index ->
                (frame[maskOffset + 4 + index].toInt() xor mask[index and 3].toInt()).toByte()
            }
            assertContentEquals(payload, decoded)
        }
    }

    @Test
    fun readsBinaryMessageAndReassemblesFragments() {
        val input = serverFrame(0x2, "hello ".toByteArray(), fin = false) +
            serverFrame(0x0, "world".toByteArray(), fin = true)
        val result = WebSocketFrameCodec().readMessage(ByteArrayInputStream(input), ByteArrayOutputStream())
        assertContentEquals("hello world".toByteArray(), result)
    }

    @Test
    fun reassemblesEmptyFirstFragment() {
        val input = serverFrame(0x2, byteArrayOf(), fin = false) +
            serverFrame(0x0, "tail".toByteArray(), fin = true)
        val result = WebSocketFrameCodec().readMessage(ByteArrayInputStream(input), ByteArrayOutputStream())
        assertContentEquals("tail".toByteArray(), result)
    }

    @Test
    fun respondsToPingAndSkipsPong() {
        val output = ByteArrayOutputStream()
        val input = serverFrame(0x9, byteArrayOf(1, 2, 3)) +
            serverFrame(0xa, byteArrayOf()) +
            serverFrame(0x2, "data".toByteArray())
        val result = WebSocketFrameCodec().readMessage(ByteArrayInputStream(input), output)
        assertContentEquals("data".toByteArray(), result)
        assertTrue(output.toByteArray().isNotEmpty())
        assertTrue(output.toByteArray()[0].toInt() and 0xff == 0x8a)
    }

    @Test
    fun acceptsMaskedServerFramesAndCloseEndsStream() {
        val frame = serverFrame(0x2, "masked".toByteArray(), masked = true)
        val result = WebSocketFrameCodec().readMessage(ByteArrayInputStream(frame), ByteArrayOutputStream())
        assertContentEquals("masked".toByteArray(), result)

        val output = ByteArrayOutputStream()
        val close = serverFrame(0x8, byteArrayOf(0x03, 0xe8.toByte()))
        assertNull(WebSocketFrameCodec().readMessage(ByteArrayInputStream(close), output))
        assertTrue(output.toByteArray().isNotEmpty())
    }

    @Test
    fun capturesCloseCodeReasonAndBytesReceived() {
        val codec = WebSocketFrameCodec()
        val output = ByteArrayOutputStream()
        val data = serverFrame(0x2, "reply".toByteArray())
        val closePayload = byteArrayOf(0x03, 0xe8.toByte()) + "normal".toByteArray()
        assertContentEquals("reply".toByteArray(), codec.readMessage(ByteArrayInputStream(data), output))
        assertNull(codec.readMessage(ByteArrayInputStream(serverFrame(0x8, closePayload)), output))
        assertEquals(1000, codec.lastCloseFrame?.code)
        assertEquals("normal", codec.lastCloseFrame?.reason)
        assertEquals(5L, codec.lastCloseFrame?.afterBytes)
    }

    @Test
    fun rejectsOversizedAndInvalidFragmentSequences() {
        val oversized = byteArrayOf(0x82.toByte(), 0x7e, 0x01, 0x00) // 256 bytes
        assertFailsWith<IllegalArgumentException> {
            WebSocketFrameCodec(maxMessageBytes = 128).readMessage(
                ByteArrayInputStream(oversized), ByteArrayOutputStream()
            )
        }
        assertFailsWith<IllegalArgumentException> {
            WebSocketFrameCodec().readMessage(
                ByteArrayInputStream(serverFrame(0x0, byteArrayOf(1))),
                ByteArrayOutputStream()
            )
        }
    }

    private fun serverFrame(opcode: Int, payload: ByteArray, fin: Boolean = true, masked: Boolean = false): ByteArray {
        val header = ByteArrayOutputStream()
        header.write((if (fin) 0x80 else 0) or opcode)
        val maskBit = if (masked) 0x80 else 0
        when {
            payload.size < 126 -> header.write(maskBit or payload.size)
            payload.size < 65536 -> {
                header.write(maskBit or 126)
                header.write(payload.size ushr 8)
                header.write(payload.size)
            }
            else -> error("fixture too large")
        }
        if (!masked) {
            header.write(payload)
        } else {
            val mask = byteArrayOf(1, 2, 3, 4)
            header.write(mask)
            payload.forEachIndexed { index, value -> header.write(value.toInt() xor mask[index and 3].toInt()) }
        }
        return header.toByteArray()
    }
}
