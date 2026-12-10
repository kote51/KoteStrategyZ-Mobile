package com.kotestrategyz.android

import android.content.Context
import android.os.SystemClock
import com.kotestrategyz.core.MtProtoPlainProbe
import com.kotestrategyz.core.MtProtoProbeClient
import com.kotestrategyz.core.MtProtoProbeHandshake
import com.kotestrategyz.core.MtProtoHandshakeInspector
import com.kotestrategyz.core.MtProtoTransport
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

data class MtProtoRelayProbeResult(
    val passed: Boolean,
    val latencyMs: Long,
    val detail: String,
)

/** End-to-end health check requiring a nonce-matched Telegram resPQ response. */
object MtProtoProxyHealthProbe {
    fun probe(settings: MtProtoProxySettings, timeoutMillis: Int = 25_000, context: Context? = null): MtProtoRelayProbeResult {
        require(timeoutMillis > 0)
        val started = SystemClock.elapsedRealtime()
        context?.let { KszEventLog.record(it, "mtproto_probe_started", details = mapOf("port" to settings.port.toString())) }
        val secret = settings.secretBytes()
        val transport = MtProtoTransport.INTERMEDIATE
        val init = MtProtoProbeHandshake.create(secret, dcId = 2, transport = transport)
        val client = MtProtoProbeClient(init, secret)
        val nonce = MtProtoPlainProbe.newNonce()
        val firstPacket = client.encrypt(MtProtoPlainProbe.buildReqPq(transport, nonce))
        var socket: Socket? = null
        return try {
            val connected = Socket()
            socket = connected
            connected.connect(InetSocketAddress(settings.host, settings.port), timeoutMillis)
            val deadline = started + timeoutMillis
            connected.soTimeout = remainingTimeout(deadline)
            // obfuscated2 is a two-way handshake: Telegram sends its own
            // encrypted 64-byte handshake reply before the MTProto stream.
            // Consume it first so the probe cipher is aligned at byte 64.
            val encryptedServerHandshake = readExact(
                connected, MtProtoHandshakeInspector.HANDSHAKE_SIZE, deadline,
            )
            val serverHandshake = client.decrypt(encryptedServerHandshake)
            if (serverHandshake.size != MtProtoHandshakeInspector.HANDSHAKE_SIZE) {
                throw IOException("INVALID_MTPROTO_SERVER_HANDSHAKE")
            }
            context?.let {
                KszEventLog.record(it, "mtproto_probe_server_handshake_received",
                    details = mapOf("bytes" to serverHandshake.size.toString()))
            }

            connected.getOutputStream().write(firstPacket)
            connected.getOutputStream().flush()
            val encrypted = readExact(connected, MtProtoPlainProbe.minReplySize(transport), deadline)
            val decoded = client.decrypt(encrypted)
            if (!MtProtoPlainProbe.isResPq(decoded, transport, nonce)) {
                throw IOException("INVALID_TELEGRAM_MTPROTO_RESPPQ")
            }
            val elapsed = SystemClock.elapsedRealtime() - started
            context?.let { KszEventLog.record(it, "mtproto_probe_succeeded", details = mapOf("result" to "resPQ_nonce_matched", "duration_ms" to elapsed.toString())) }
            MtProtoRelayProbeResult(true, elapsed, "MTPROTO_LOCAL_RELAY_RESPQ_OK")
        } catch (error: Exception) {
            val elapsed = SystemClock.elapsedRealtime() - started
            context?.let { KszEventLog.record(it, "mtproto_probe_failed", "WARN", mapOf("reason" to error.javaClass.simpleName, "duration_ms" to elapsed.toString())) }
            MtProtoRelayProbeResult(
                false,
                elapsed,
                error.javaClass.simpleName + (error.message?.let { ":$it" } ?: ""),
            )
        } finally {
            runCatching { socket?.close() }
        }
    }

    private fun remainingTimeout(deadline: Long): Int {
        val remaining = deadline - SystemClock.elapsedRealtime()
        if (remaining <= 0L) throw SocketTimeoutException("MTPROTO_PROBE_DEADLINE_EXCEEDED")
        return remaining.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    private fun readExact(socket: Socket, count: Int, deadline: Long): ByteArray {
        val input = socket.getInputStream()
        val result = ByteArray(count)
        var offset = 0
        while (offset < count) {
            socket.soTimeout = remainingTimeout(deadline)
            val countRead = input.read(result, offset, count - offset)
            if (countRead < 0) throw IOException("MTPROTO_RELAY_EOF")
            offset += countRead
        }
        return result
    }
}
