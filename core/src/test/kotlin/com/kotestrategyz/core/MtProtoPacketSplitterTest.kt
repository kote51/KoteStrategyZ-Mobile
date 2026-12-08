package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class MtProtoPacketSplitterTest {
    @Test
    fun splitsIntermediatePacketsAcrossArbitraryChunks() {
        val packets = listOf(intermediate(ByteArray(8) { 1 }), intermediate(ByteArray(12) { 2 }))
        assertSplits(MtProtoTransport.INTERMEDIATE, packets, listOf(2, 1, 7, 4, 3))
    }

    @Test
    fun splitsAbridgedNormalAndExtendedPackets() {
        val small = abridged(ByteArray(8) { 3 })
        val extendedPayload = ByteArray(512) { 4 }
        val extended = byteArrayOf(0x7f, 0x80.toByte(), 0x00, 0x00) + extendedPayload
        assertSplits(MtProtoTransport.ABRIDGED, listOf(small, extended), listOf(1, 2, 3, 5, 40))
    }

    @Test
    fun keepsPartialTailUntilFlush() {
        val packet = intermediate(ByteArray(32) { 7 })
        val splitter = MtProtoPacketSplitter(MtProtoTransport.INTERMEDIATE)
        val partial = packet.copyOfRange(0, 9)
        assertEquals(0, splitter.split(encrypt(partial), partial).size)
        assertContentEquals(encrypt(partial), splitter.flush().single())
        assertEquals(0, splitter.flush().size)
    }

    @Test
    fun invalidLaterPacketDoesNotDuplicatePreviouslyParsedPacket() {
        val first = intermediate(ByteArray(8) { 1 })
        val invalidTail = byteArrayOf(0, 0, 0, 0, 9, 10)
        val plain = first + invalidTail
        val encrypted = encrypt(plain)
        val result = MtProtoPacketSplitter(MtProtoTransport.INTERMEDIATE)
            .split(encrypted, plain)
        assertByteArrayListEquals(
            listOf(encrypt(first), encrypt(invalidTail)),
            result,
        )
    }

    @Test
    fun invalidZeroLengthDisablesSplittingWithoutDroppingBytes() {
        val splitter = MtProtoPacketSplitter(MtProtoTransport.INTERMEDIATE)
        val invalid = byteArrayOf(0, 0, 0, 0, 10, 11)
        assertByteArrayListEquals(listOf(encrypt(invalid)), splitter.split(encrypt(invalid), invalid))
        val next = byteArrayOf(12, 13)
        assertByteArrayListEquals(listOf(encrypt(next)), splitter.split(encrypt(next), next))
    }

    private fun assertSplits(transport: MtProtoTransport, packets: List<ByteArray>, chunkSizes: List<Int>) {
        val plain = packets.fold(ByteArray(0)) { acc, packet -> acc + packet }
        val cipher = encrypt(plain)
        val splitter = MtProtoPacketSplitter(transport)
        val output = ArrayList<ByteArray>()
        var offset = 0
        for (size in chunkSizes) {
            if (offset >= plain.size) break
            val end = minOf(offset + size, plain.size)
            output += splitter.split(cipher.copyOfRange(offset, end), plain.copyOfRange(offset, end))
            offset = end
        }
        if (offset < plain.size) {
            output += splitter.split(cipher.copyOfRange(offset, cipher.size), plain.copyOfRange(offset, plain.size))
        }
        assertByteArrayListEquals(packets.map(::encrypt), output)
    }

    private fun abridged(payload: ByteArray): ByteArray {
        val words = payload.size / 4
        require(payload.size % 4 == 0 && words < 0x7f)
        return byteArrayOf(words.toByte()) + payload
    }

    private fun intermediate(payload: ByteArray): ByteArray =
        byteArrayOf(payload.size.toByte(), 0, 0, 0) + payload

    private fun assertByteArrayListEquals(expected: List<ByteArray>, actual: List<ByteArray>) {\n        assertEquals(expected.size, actual.size)\n        expected.zip(actual).forEach { (left, right) -> assertContentEquals(left, right) }\n    }\n\n    private fun encrypt(input: ByteArray): ByteArray =
        ByteArray(input.size) { index -> (input[index].toInt() xor 0x5a).toByte() }
}
