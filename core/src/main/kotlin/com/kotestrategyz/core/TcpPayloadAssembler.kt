package com.kotestrategyz.core

/**
 * Small bounded TCP payload accumulator for early-flow protocol inspection.
 *
 * It handles contiguous in-order segments and retransmitted overlaps. A gap
 * resets the stream rather than joining unrelated bytes. This is intentionally
 * not a full TCP implementation: out-of-order queues, wraparound comparison,
 * retransmission timers and long-lived stream tracking belong in the VPN adapter.
 */
class TcpPayloadAssembler(
    private val maxBytesPerFlow: Int = 16 * 1024,
) {
    private data class Stream(var nextSequence: Long, val bytes: ArrayList<Byte>)
    private val streams = LinkedHashMap<String, Stream>()

    init {
        require(maxBytesPerFlow > 0)
    }

    @Synchronized
    fun append(
        flowKey: String,
        sequenceNumber: Long,
        payload: ByteArray,
        syn: Boolean = false,
        fin: Boolean = false,
        rst: Boolean = false,
    ): ByteArray? {
        require(flowKey.isNotBlank())
        if (rst || fin) {
            streams.remove(flowKey)
            return null
        }
        if (payload.isEmpty()) {
            if (syn && !streams.containsKey(flowKey)) {
                streams[flowKey] = Stream((sequenceNumber + 1) and 0xffffffffL, ArrayList())
            }
            return streams[flowKey]?.bytes?.toByteArray()
        }

        val payloadSequence = (sequenceNumber + if (syn) 1 else 0) and 0xffffffffL
        var stream = streams[flowKey]
        if (stream == null) {
            stream = Stream(payloadSequence, ArrayList())
            streams[flowKey] = stream
        }

        val expected = stream.nextSequence
        if (payloadSequence > expected) {
            // Missing bytes: do not fabricate a ClientHello by concatenating a gap.
            streams.remove(flowKey)
            return null
        }

        val overlap = (expected - payloadSequence).coerceAtLeast(0).toInt()
        if (overlap >= payload.size) return stream.bytes.toByteArray()
        val remaining = payload.size - overlap
        if (stream.bytes.size + remaining > maxBytesPerFlow) {
            streams.remove(flowKey)
            return null
        }

        for (i in overlap until payload.size) stream.bytes.add(payload[i])
        stream.nextSequence = (expected + remaining) and 0xffffffffL
        return stream.bytes.toByteArray()
    }

    @Synchronized
    fun remove(flowKey: String) {
        streams.remove(flowKey)
    }

    @Synchronized
    fun clear() {
        streams.clear()
    }

    @Synchronized
    fun size(): Int = streams.size
}
