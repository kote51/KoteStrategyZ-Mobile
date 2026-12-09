package com.kotestrategyz.android

import com.kotestrategyz.core.MtProtoCryptoSession
import com.kotestrategyz.core.MtProtoDcRouteCatalog
import com.kotestrategyz.core.MtProtoHandshakeInspector
import com.kotestrategyz.core.MtProtoPacketSplitter
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Optional loopback MTProto proxy. Telegram must be configured once with the
 * generated tg://proxy link. All outbound relay sockets are VPN-protected.
 */
class MtProtoProxyServer(
    private val settings: MtProtoProxySettings,
    private val protectSocket: (Socket) -> Boolean,
    private val connectTimeoutMillis: Int = 10_000,
    maxConcurrentClients: Int = 16,
) : Closeable {
    private val clientSlots = Semaphore(maxConcurrentClients.also { require(it in 1..16) })
    private val running = AtomicBoolean(false)
    private val handlers: ExecutorService = Executors.newCachedThreadPool()
    private val clients = ConcurrentHashMap<Socket, Boolean>()
    @Volatile private var listener: ServerSocket? = null
    @Volatile private var acceptThread: Thread? = null

    @Synchronized
    fun start() {
        check(running.compareAndSet(false, true)) { "MTProto proxy already started" }
        try {
            val server = ServerSocket()
            server.reuseAddress = true
            server.bind(InetSocketAddress(InetAddress.getByName(settings.host), settings.port))
            listener = server
            acceptThread = Thread({
                while (running.get()) {
                    try {
                        val client = server.accept()
                        if (!clientSlots.tryAcquire()) {
                            runCatching { client.close() }
                            continue
                        }
                        clients[client] = true
                        try {
                            handlers.execute {
                                try {
                                    handleClient(client)
                                } finally {
                                    clients.remove(client)
                                    clientSlots.release()
                                    runCatching { client.close() }
                                }
                            }
                        } catch (rejected: RejectedExecutionException) {
                            clients.remove(client)
                            clientSlots.release()
                            runCatching { client.close() }
                        }
                    } catch (error: IOException) {
                        if (running.get()) android.util.Log.w(TAG, "MTProto accept failed", error)
                    }
                }
            }, "KSZ-MTProto-Accept").apply {
                isDaemon = true
                start()
            }
        } catch (error: Exception) {
            running.set(false)
            runCatching { listener?.close() }
            listener = null
            throw error
        }
    }

    /** True only while the loopback socket is bound and its accept loop is alive. */
    fun isRunning(): Boolean {
        val server = listener ?: return false
        val thread = acceptThread ?: return false
        return running.get() && server.isBound && !server.isClosed && thread.isAlive
    }

    private fun handleClient(client: Socket) {
        var transport: RelayTransport? = null
        try {
            client.soTimeout = 10_000
            val handshake = ByteArray(MtProtoHandshakeInspector.HANDSHAKE_SIZE)
            DataInputStream(client.getInputStream()).readFully(handshake)
            val parsed = MtProtoHandshakeInspector.inspect(handshake, settings.secretBytes())
                ?: throw IOException("INVALID_MTPROTO_HANDSHAKE")
            val route = MtProtoDcRouteCatalog.route(parsed.dcId, parsed.isMedia)
                ?: throw IOException("UNSUPPORTED_TELEGRAM_DC")
            val session = MtProtoCryptoSession.create(handshake, settings.secretBytes())
                ?: throw IOException("MTPROTO_SESSION_INIT_FAILED")

            val relayTransport = connectRelay(route)
            transport = relayTransport
            relayTransport.send(session.relayInit)
            client.soTimeout = 0

            val splitter = if (relayTransport.isWebSocket) MtProtoPacketSplitter(parsed.transport) else null
            val clientToRelay = Thread({
                try {
                    val input = client.getInputStream()
                    val buffer = ByteArray(16 * 1024)
                    while (running.get() && !client.isClosed) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (count == 0) continue
                        val encrypted = buffer.copyOf(count)
                        val plain = session.decryptFromClient(encrypted)
                        val relayEncrypted = session.encryptToTelegram(plain)
                        val packets = splitter?.split(relayEncrypted, plain) ?: listOf(relayEncrypted)
                        packets.forEach(relayTransport::send)
                    }
                    splitter?.flush()?.forEach(relayTransport::send)
                } catch (error: Exception) {
                    if (running.get()) android.util.Log.d(TAG, "MTProto client stream ended", error)
                } finally {
                    runCatching { relayTransport.close() }
                    runCatching { client.close() }
                }
            }, "KSZ-MTProto-Up")

            val relayToClient = Thread({
                try {
                    val output = client.getOutputStream()
                    while (running.get() && !client.isClosed) {
                        val encrypted = relayTransport.receive() ?: break
                        val plain = session.decryptFromTelegram(encrypted)
                        val toClient = session.encryptToClient(plain)
                        output.write(toClient)
                        output.flush()
                    }
                } catch (error: Exception) {
                    if (running.get()) android.util.Log.d(TAG, "MTProto relay stream ended", error)
                } finally {
                    runCatching { relayTransport.close() }
                    runCatching { client.close() }
                }
            }, "KSZ-MTProto-Down")

            clientToRelay.isDaemon = true
            relayToClient.isDaemon = true
            clientToRelay.start()
            relayToClient.start()
            clientToRelay.join()
            relayToClient.join()
        } catch (error: Exception) {
            if (running.get()) android.util.Log.w(TAG, "MTProto session rejected", error)
        } finally {
            runCatching { transport?.close() }
            runCatching { client.close() }
        }
    }

    private fun connectRelay(route: com.kotestrategyz.core.MtProtoDcRoute): RelayTransport {
        val connector = MtProtoTlsWebSocketConnector(protectSocket, connectTimeoutMillis)
        for (host in route.websocketHosts) {
            try {
                // The WebSocket hostname is a separate HTTPS endpoint; do not pin it to the raw MTProto DC IP.
                // Keep the hostname for DNS, TLS SNI and certificate verification.
                return WebSocketRelayTransport(connector.connect(host, route.websocketPath))
            } catch (error: Exception) {
                android.util.Log.i(TAG, "Telegram WS endpoint failed: $host", error)
            }
        }

        val socket = Socket()
        if (!protectSocket(socket)) throw IOException("VPN_SOCKET_PROTECT_FAILED")
        socket.tcpNoDelay = true
        socket.connect(InetSocketAddress(route.fallbackIpv4, route.port), connectTimeoutMillis)
        socket.soTimeout = 0
        return TcpRelayTransport(socket)
    }

    override fun close() {
        if (!running.compareAndSet(true, false)) return
        runCatching { listener?.close() }
        listener = null
        clients.keys.forEach { runCatching { it.close() } }
        clients.clear()
        handlers.shutdownNow()
        runCatching { acceptThread?.join(1500) }
        acceptThread = null
    }

    private interface RelayTransport : Closeable {
        val isWebSocket: Boolean
        fun send(data: ByteArray)
        fun receive(): ByteArray?
    }

    private class WebSocketRelayTransport(
        private val socket: MtProtoWebSocketConnection,
    ) : RelayTransport {
        override val isWebSocket = true
        override fun send(data: ByteArray) = socket.sendBinary(data)
        override fun receive(): ByteArray? = socket.receiveMessage()
        override fun close() = socket.close()
    }

    private class TcpRelayTransport(private val socket: Socket) : RelayTransport {
        override val isWebSocket = false
        override fun send(data: ByteArray) {
            socket.getOutputStream().write(data)
            socket.getOutputStream().flush()
        }
        override fun receive(): ByteArray? {
            val buffer = ByteArray(16 * 1024)
            val count = socket.getInputStream().read(buffer)
            return if (count < 0) null else buffer.copyOf(count)
        }
        override fun close() = socket.close()
    }

    companion object {
        private const val TAG = "KSZ-MTProto"
    }
}
