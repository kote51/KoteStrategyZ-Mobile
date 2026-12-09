package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class QuicPacketInspectorTest {
    @Test
    fun recognizesQuicV1Initial() {
        assertTrue(QuicPacketInspector.isInitial(initialPacket(version = 1, type = 0)))
    }

    @Test
    fun recognizesQuicV2InitialType() {
        assertTrue(QuicPacketInspector.isInitial(initialPacket(version = 0x6b3343cf, type = 1)))
    }

    @Test
    fun rejectsRetryHandshakeShortAndMalformedPackets() {
        assertFalse(QuicPacketInspector.isInitial(initialPacket(version = 1, type = 3)))
        assertFalse(QuicPacketInspector.isInitial(byteArrayOf(0x40, 1, 2, 3)))
        assertFalse(QuicPacketInspector.isInitial(initialPacket(version = 1, type = 0).copyOf(7)))
    }

    private fun initialPacket(version: Long, type: Int): ByteArray =
        byteArrayOf(
            (0xc0 or (type shl 4)).toByte(),
            (version ushr 24).toByte(), (version ushr 16).toByte(),
            (version ushr 8).toByte(), version.toByte(),
            0, // DCID length
            0, // SCID length
            0, // token length
            1, // protected payload length
            0 // minimal payload byte
        )
}
