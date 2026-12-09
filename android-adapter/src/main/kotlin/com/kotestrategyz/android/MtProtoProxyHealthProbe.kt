package com.kotestrategyz.android

import android.os.SystemClock
import com.kotestrategyz.core.MtProtoHandshakeInspector
import com.kotestrategyz.core.MtProtoProbeHandshake
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

data class MtProtoRelayProbeResult(
    val passed: Boolean,
    val latencyMs: Long,
    val detail: String,
)

/**
 * End-to-end health check for the local MTProto relay. It connects to the
 * loopback listener, sends a valid obfuscated2 init, and requires a decrypted
 * 64-byte Telegram server handshake to come back through the relay.
 */
object MtProtoProxyHealthProbe {
    fun probe(
        settings: MtProtoProxySettings,
        timeoutMillis: Int = 15_000,
    ): MtProtoRelayProbeResult {
        require(timeoutMillis > 0)
        val started = SystemClock.elapsedRealtime()
        val secret = settings.secretBytes()
        val clientInit = MtProtoProbeHandshake.create(secret, dcId = 2)
        var socket: Socket? = null
        return try {
            val client = Socket()
            socket = client
            client.connect(InetSocketAddress(settings.host, settings.port), timeoutMillis)
            client.soTimeout = timeoutMillis
            client.getOutputStream().write(clientInit)
            client.getOutputStream().flush()

            val encryptedReply = readExact(
                client,
                MtProtoHandshakeInspector.HANDSHAKE_SIZE,
            )
            val decodedReply = MtProtoProbeHandshake.decryptServerHandshake(
                clientInit,
                secret,
                encryptedReply,
            )
            if (decodedReply.size != MtProtoHandshakeInspector.HANDSHAKE_SIZE ||
                decodedReply.all { it == 0.toByte() }
            ) {
                throw IOException("INVALID_TELEGRAM_MTPROTO_REPLY")
            }
            MtProtoRelayProbeResult(
                passed = true,
                latencyMs = SystemClock.elapsedRealtime() - started,
                detail = "MTPROTO_LOCAL_RELAY_HANDSHAKE_OK",
            )
        } catch (error: Exception) {
            MtProtoRelayProbeResult(
                passed = false,
                latencyMs = SystemClock.elapsedRealtime() - started,
                detail = error.javaClass.simpleName,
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
            val read = input.read(result, offset, count - offset)
            if (read < 0) throw IOException("MTPROTO_RELAY_EOF")
            offset += read
        }
        return result
    }
}
