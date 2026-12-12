package com.kotestrategyz.android

import android.content.Context
import android.os.SystemClock
import com.kotestrategyz.core.MtProtoPlainProbe
import com.kotestrategyz.core.MtProtoProbeClient
import com.kotestrategyz.core.MtProtoProbeHandshake
import com.kotestrategyz.core.MtProtoTransport
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * Marks loopback sockets created by the service's own health probe so their
 * intentionally short lifetime is not confused with a Telegram client session.
 */
internal object MtProtoInternalProbeRegistry {
    private val sourcePorts = java.util.concurrent.ConcurrentHashMap<Int, Long>()
    private const val TTL_MS = 30_000L

    fun register(port: Int) {
        val now = SystemClock.elapsedRealtime()
        sourcePorts.entries.removeIf { it.value <= now }
        sourcePorts[port] = now + TTL_MS
    }

    fun consume(port: Int): Boolean {
        val expiry = sourcePorts.remove(port) ?: return false
        return expiry > SystemClock.elapsedRealtime()
    }

    fun unregister(port: Int) {
        sourcePorts.remove(port)
    }
}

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
        var registeredSourcePort: Int? = null
        return try {
            val connected = Socket()
            socket = connected
            connected.bind(InetSocketAddress(InetAddress.getByName(settings.host), 0))
            registeredSourcePort = connected.localPort
            MtProtoInternalProbeRegistry.register(connected.localPort)
            connected.connect(InetSocketAddress(settings.host, settings.port), timeoutMillis)
            val deadline = started + timeoutMillis
            connected.soTimeout = remainingTimeout(deadline)
            // Send the obfuscated2 header and first encrypted MTProto packet
            // together. Telegram does not emit its handshake reply until it
            // has received the client's initial bytes.
            connected.getOutputStream().write(init + firstPacket)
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
            registeredSourcePort?.let(MtProtoInternalProbeRegistry::unregister)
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
