package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNull

class TcpPayloadAssemblerTest {
    @Test
    fun joinsContiguousSegments() {
        val assembler = TcpPayloadAssembler()
        assertContentEquals(byteArrayOf(1, 2), assembler.append("flow", 100, byteArrayOf(1, 2)))
        assertContentEquals(byteArrayOf(1, 2, 3, 4), assembler.append("flow", 102, byteArrayOf(3, 4)))
    }

    @Test
    fun ignoresRetransmittedOverlap() {
        val assembler = TcpPayloadAssembler()
        assembler.append("flow", 100, byteArrayOf(1, 2, 3))
        assertContentEquals(byteArrayOf(1, 2, 3, 4), assembler.append("flow", 102, byteArrayOf(3, 4)))
    }

    @Test
    fun clearsOnGapResetAndSizeLimit() {
        val assembler = TcpPayloadAssembler(maxBytesPerFlow = 3)
        assembler.append("flow", 100, byteArrayOf(1, 2))
        assertNull(assembler.append("flow", 105, byteArrayOf(6)))
        assertNull(assembler.append("flow", 200, byteArrayOf(1, 2, 3, 4)))
        assertNull(assembler.append("flow", 300, byteArrayOf(1), rst = true))
    }
}
