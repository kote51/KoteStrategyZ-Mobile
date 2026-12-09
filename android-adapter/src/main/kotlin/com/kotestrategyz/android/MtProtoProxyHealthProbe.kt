package com.kotestrategyz.android

import android.os.SystemClock
import com.kotestrategyz.core.MtProtoPlainProbe
import com.kotestrategyz.core.MtProtoProbeClient
import com.kotestrategyz.core.MtProtoProbeHandshake
import com.kotestrategyz.core.MtProtoTransport
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

data class MtProtoRelayProbeResult(
    val passed: Boolean,
    val latencyMs: Long,
    val detail: String,
)

/** End-to-end health check requiring a nonce-matched Telegram resPQ response. */
object MtProtoProxyHealthProbe {
    fun probe(settings: MtProtoProxySettings, timeoutMillis: Int = 15_000): MtProtoRelayProbeResult {
        require(timeoutMillis > 0)
        val started = SystemClock.elapsedRealtime()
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
            connected.soTimeout = timeoutMillis
            connected.getOutputStream().write(init + firstPacket)
            connected.getOutputStream().flush()
            val encrypted = readExact(connected, MtProtoPlainProbe.minReplySize(transport))
            val decoded = client.decrypt(encrypted)
            if (!MtProtoPlainProbe.isResPq(decoded, transport, nonce)) {
                throw IOException("INVALID_TELEGRAM_MTPROTO_RESPPQ")
            }
            MtProtoRelayProbeResult(true, SystemClock.elapsedRealtime() - started, "MTPROTO_LOCAL_RELAY_RESPQ_OK")
        } catch (error: Exception) {
            MtProtoRelayProbeResult(
                false,
                SystemClock.elapsedRealtime() - started,
                error.javaClass.simpleName + (error.message?.let { ":$it" } ?: ""),
            )
        } finally {
            runCatching { socket?.close() }
        }
    }

    private fun readExact(socket: Socket, count: Int): ByteArray {
        val input = socket.getInputStream()
        val result = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val countRead = input.read(result, offset, count - offset)
            if (countRead < 0) throw IOException("MTPROTO_RELAY_EOF")
            offset += countRead
        }
        return result
    }
}
