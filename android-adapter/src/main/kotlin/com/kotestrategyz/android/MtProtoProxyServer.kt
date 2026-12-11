package com.kotestrategyz.android

import android.content.Context
import com.kotestrategyz.core.MtProtoCryptoSession
import com.kotestrategyz.core.MtProtoDcRouteCatalog
import com.kotestrategyz.core.MtProtoHandshakeInspector
import com.kotestrategyz.core.MtProtoPacketSplitter
import com.kotestrategyz.core.MtProxyCryptoSession
import com.kotestrategyz.core.TelegramTransportId
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Optional loopback MTProto proxy. Telegram must be configured once with the
 * generated tg://proxy link. The socket-preparation callback decides whether an
 * upstream socket bypasses KSZ's own TUN or is left to route through AmneziaWG.
 */
class MtProtoProxyServer(
    private val settings: MtProtoProxySettings,
    private val prepareSocket: (Socket) -> Boolean,
    private val connectTimeoutMillis: Int = 10_000,
    maxConcurrentClients: Int = 64,
    private val eventContext: Context? = null,
    private val verifyConnected: ((Socket) -> Boolean)? = null,
    private val resolveHost: (String) -> Array<InetAddress> = { InetAddress.getAllByName(it) },
    private val mtProxyEndpoint: MtProxyEndpoint? = null,
) : Closeable {
    private val clientSlots = Semaphore(maxConcurrentClients.also { require(it in 1..256) })
    private val running = AtomicBoolean(false)
    private val handlers: ExecutorService = Executors.newCachedThreadPool()
    private val clients = ConcurrentHashMap<Socket, Boolean>()
    // Serialize candidate chains without holding this object's monitor while
    // network I/O blocks; status/cooldown logging remains independently callable.
    private val relaySelectionLock = java.util.concurrent.locks.ReentrantLock()
    @Volatile private var listener: ServerSocket? = null
    @Volatile private var acceptThread: Thread? = null
    private var consecutiveRelayFailures = 0
    @Volatile private var lastKnownGoodTransport: com.kotestrategyz.core.TelegramTransportId? = null
    @Volatile private var lastKnownGoodWebSocketHost: String? = null
    private var nextRelayAttemptAtMs = 0L
    private var lastCooldownLogAtMs = 0L
    private var lastAdmissionCooldownLogAtMs = 0L
    private var lastSessionFailureLogAtMs = 0L
    private var suppressedSessionFailures = 0L

    @Synchronized
    fun start() {
        check(running.compareAndSet(false, true)) { "MTProto proxy already started" }
        try {
            val server = ServerSocket()
            server.reuseAddress = true
            server.bind(InetSocketAddress(InetAddress.getByName(settings.host), settings.port))
            listener = server
            record("mtproto_listener_bound", details = mapOf("port" to settings.port.toString()))
            acceptThread = Thread({
                while (running.get()) {
                    try {
                        val client = server.accept()
                        // While Telegram upstream is in backoff, reject new local
                        // sessions at the accept boundary. Do not create a handler,
                        // log a failed session, or release a slot for every retry.
                        if (rejectClientDuringCooldown()) {
                            runCatching { client.close() }
                            continue
                        }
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

    /** Number of currently accepted local Telegram clients (not upstream health). */
    fun activeClientCount(): Int = clients.size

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
            val selected = connectRelay(route, handshake)
            val relayTransport = selected.transport
            val session = selected.session
            val serverHandshake = selected.serverHandshake
            val mtProxySession = selected.mtProxySession
            transport = relayTransport
            record("mtproto_client_session_started", details = mapOf(
                "dc" to parsed.dcId.toString(),
                "transport" to parsed.transport.name,
            ))
            client.getOutputStream().write(session.encryptToClient(serverHandshake))
            client.getOutputStream().flush()
            record("mtproto_relay_transport_selected", details = mapOf(
                "dc" to parsed.dcId.toString(),
                "transport" to relayTransport.transportId.name.lowercase(),
                "stage" to "obfuscated2_server_handshake",
            ))
            record("mtproto_relay_server_handshake_bridged", details = mapOf(
                "dc" to parsed.dcId.toString(),
                "transport" to relayTransport.transportId.name.lowercase(),
                "bytes" to serverHandshake.size.toString(),
            ))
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
                        val relayEncrypted = mtProxySession?.encryptToProxy(plain) ?: session.encryptToTelegram(plain)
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
                        val plain = mtProxySession?.decryptFromProxy(encrypted) ?: session.decryptFromTelegram(encrypted)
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
            recordSessionFailure(error)
            if (running.get()) android.util.Log.w(TAG, "MTProto session rejected", error)
        } finally {
            runCatching { transport?.close() }
            runCatching { client.close() }
            // A failed pre-relay attempt is already represented by the aggregated
            // failure event. Emit "closed" only for a session that reached a relay.
            if (transport != null) record("mtproto_client_session_closed")
        }
    }

    @Synchronized
    private fun recordSessionFailure(error: Exception) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastSessionFailureLogAtMs < 5_000L) {
            suppressedSessionFailures++
            return
        }
        val suppressed = suppressedSessionFailures
        suppressedSessionFailures = 0L
        lastSessionFailureLogAtMs = now
        record("mtproto_client_session_failed", "WARN", mapOf(
            "reason" to error.javaClass.simpleName,
            "detail" to (error.message ?: "no_message").take(120),
            "suppressed" to suppressed.toString()
        ))
    }

    @Synchronized
    private fun rejectClientDuringCooldown(): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        val waitMs = nextRelayAttemptAtMs - now
        if (waitMs <= 0L) return false
        if (now - lastAdmissionCooldownLogAtMs >= 5_000L) {
            lastAdmissionCooldownLogAtMs = now
            record("mtproto_client_rejected_upstream_cooldown", "WARN", mapOf(
                "wait_ms" to waitMs.toString(),
                "failures" to consecutiveRelayFailures.toString()
            ))
        }
        return true
    }

    /** Serialize transport probes and selection without monopolizing the object monitor. */
    private fun connectRelay(
        route: com.kotestrategyz.core.MtProtoDcRoute,
        clientHandshake: ByteArray,
    ): SelectedRelayTransport {
        relaySelectionLock.lock()
        try {
        val waitMs = synchronized(this) {
            (nextRelayAttemptAtMs - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        }
        if (waitMs > 0L) {
            record("mtproto_relay_circuit_open", "WARN", mapOf(
                "wait_ms" to waitMs.toString(),
                "failures" to synchronized(this) { consecutiveRelayFailures }.toString(),
                "dc" to route.dcId.toString(),
            ))
            throw IOException("MTPROTO_UPSTREAM_COOLDOWN_" + waitMs + "MS")
        }

        // TCP connect, TLS and HTTP 101 are only intermediate stages. A
        // candidate is selected only after a complete obfuscated2 server reply.
        val configured = linkedSetOf(
            TelegramTransportId.WSS,
            TelegramTransportId.NATIVE_TCP,
        ).apply {
            if (mtProxyEndpoint != null) add(TelegramTransportId.MTPROXY)
        }
        val candidates = com.kotestrategyz.core.TelegramTransportPolicy.orderedCandidates(
            configured = configured,
            lastKnownGood = lastKnownGoodTransport,
        )
        var lastError: Exception? = null
        for (candidate in candidates) {
            // Each WSS hostname is a separate end-to-end candidate. Do not stop
            // after HTTP 101: this host must also pass Obfuscated2 and resPQ.
            val websocketHosts = if (candidate == TelegramTransportId.WSS) {
                route.websocketHosts.toMutableList().apply {
                    val known = lastKnownGoodWebSocketHost
                    if (known != null && known in this) {
                        remove(known)
                        add(0, known)
                    }
                }
            } else listOf("")
            for (host in websocketHosts) {
                val candidateRoute = if (candidate == TelegramTransportId.WSS) {
                    route.copy(websocketHosts = listOf(host))
                } else route
                record("mtproto_transport_attempt_started", details = mapOf(
                    "transport" to candidate.name.lowercase(),
                    "dc" to route.dcId.toString(),
                    "candidate_host" to host,
                    "stage" to "end_to_end_probe",
                ))
                try {
                    // Validate the exact upstream socket that will be relayed.
                    // The probe advances only the upstream cipher directions;
                    // the local Telegram-client cipher directions remain untouched.
                    val probeSession = openCandidateSession(candidate, candidateRoute, clientHandshake)
                    try {
                        val nonce = com.kotestrategyz.core.MtProtoPlainProbe.newNonce()
                        val probePlain = com.kotestrategyz.core.MtProtoPlainProbe.buildReqPq(
                            probeSession.session.clientInit.transport,
                            nonce,
                        )
                        val probeCipher = probeSession.mtProxySession?.encryptToProxy(probePlain)
                            ?: probeSession.session.encryptToTelegram(probePlain)
                        probeSession.transport.setReadTimeout(MTPROTO_HANDSHAKE_TIMEOUT_MS)
                        probeSession.transport.send(probeCipher)
                        record("mtproto_req_pq_sent", details = mapOf(
                            "transport" to candidate.name.lowercase(),
                            "dc" to route.dcId.toString(),
                            "candidate_host" to host,
                            "bytes" to probeCipher.size.toString(),
                            "stage" to "req_pq",
                        ))
                        val probeTransport = probeSession.session.clientInit.transport
                        val encryptedPrefix = probeSession.transport.receiveExactly(
                            com.kotestrategyz.core.MtProtoPlainProbe.minReplySize(probeTransport),
                        )
                        val plainPrefix = probeSession.mtProxySession?.decryptFromProxy(encryptedPrefix)
                            ?: probeSession.session.decryptFromTelegram(encryptedPrefix)
                        val fullReplySize = com.kotestrategyz.core.MtProtoPlainProbe.expectedFrameSize(
                            plainPrefix,
                            probeTransport,
                        ) ?: throw IOException("MTPROTO_RESPQ_FRAME_LENGTH_INVALID")
                        val remainingReplyBytes = fullReplySize - plainPrefix.size
                        if (remainingReplyBytes < 0) throw IOException("MTPROTO_RESPQ_FRAME_LENGTH_INVALID")
                        val plainReply = if (remainingReplyBytes == 0) {
                            plainPrefix
                        } else {
                            val encryptedTail = probeSession.transport.receiveExactly(remainingReplyBytes)
                            val plainTail = probeSession.mtProxySession?.decryptFromProxy(encryptedTail)
                                ?: probeSession.session.decryptFromTelegram(encryptedTail)
                            plainPrefix + plainTail
                        }
                        if (!com.kotestrategyz.core.MtProtoPlainProbe.isResPq(
                                plainReply,
                                probeSession.session.clientInit.transport,
                                nonce,
                            )
                        ) {
                            throw IOException("MTPROTO_RES_PQ_VALIDATION_FAILED")
                        }
                        record("mtproto_transport_protocol_healthy", details = mapOf(
                            "transport" to candidate.name.lowercase(),
                            "dc" to route.dcId.toString(),
                            "candidate_host" to host,
                            "stage" to "resPQ",
                            "bytes" to plainReply.size.toString(),
                        ))
                        // Keep this same, now-proven socket and its advanced upstream
                        // cipher state. Reconnecting here would test a different socket.
                        probeSession.transport.setReadTimeout(0)
                        val recoveredFailures = synchronized(this) {
                            val previousFailures = consecutiveRelayFailures
                            consecutiveRelayFailures = 0
                            nextRelayAttemptAtMs = 0L
                            lastKnownGoodTransport = candidate
                            lastKnownGoodWebSocketHost = if (candidate == TelegramTransportId.WSS) host else null
                            previousFailures
                        }
                        if (recoveredFailures > 0) record("mtproto_relay_circuit_recovered", details = mapOf(
                            "transport" to candidate.name.lowercase(),
                            "dc" to route.dcId.toString(),
                            "candidate_host" to host,
                            "failures" to recoveredFailures.toString(),
                        ))
                        return probeSession
                    } catch (error: Exception) {
                        runCatching { probeSession.transport.close() }
                        throw error
                    }
                } catch (error: Exception) {
                    lastError = error
                    synchronized(this) {
                        if (lastKnownGoodTransport == candidate) lastKnownGoodTransport = null
                        if (lastKnownGoodWebSocketHost == host) lastKnownGoodWebSocketHost = null
                    }
                    record("mtproto_transport_attempt_failed", "WARN", mapOf(
                        "transport" to candidate.name.lowercase(),
                        "dc" to route.dcId.toString(),
                        "candidate_host" to host,
                        "stage" to "end_to_end_probe_or_session",
                        "reason" to error.javaClass.simpleName,
                        "detail" to (error.message ?: "no_message").take(120),
                    ))
                }
            }
        }

        val backoffMs = synchronized(this) {
            consecutiveRelayFailures = (consecutiveRelayFailures + 1).coerceAtMost(6)
            val delayMs = (1_000L * (1L shl (consecutiveRelayFailures - 1))).coerceAtMost(30_000L)
            nextRelayAttemptAtMs = android.os.SystemClock.elapsedRealtime() + delayMs
            delayMs
        }
        record("mtproto_relay_all_transports_failed", "WARN", mapOf(
            "dc" to route.dcId.toString(),
            "retry_in_ms" to backoffMs.toString(),
            "last_error" to (lastError?.javaClass?.simpleName ?: "unknown"),
        ))
        record("mtproto_relay_circuit_opened", "WARN", mapOf(
            "dc" to route.dcId.toString(),
            "failures" to synchronized(this) { consecutiveRelayFailures }.toString(),
            "retry_in_ms" to backoffMs.toString(),
            "reason" to (lastError?.javaClass?.simpleName ?: "unknown"),
        ))
        throw IOException("MTPROTO_ALL_UPSTREAM_TRANSPORTS_FAILED", lastError)
        } finally {
            relaySelectionLock.unlock()
        }
    }

    private fun openCandidateSession(
        candidate: TelegramTransportId,
        route: com.kotestrategyz.core.MtProtoDcRoute,
        clientHandshake: ByteArray,
    ): SelectedRelayTransport {
        val session = MtProtoCryptoSession.create(clientHandshake, settings.secretBytes())
            ?: throw IOException("MTPROTO_SESSION_INIT_FAILED")
        var transport: RelayTransport? = null
        var proxySession: MtProxyCryptoSession? = null
        try {
            val serverHandshake: ByteArray
            when (candidate) {
                TelegramTransportId.WSS,
                TelegramTransportId.NATIVE_TCP -> {
                    val openedTransport = if (candidate == TelegramTransportId.WSS) {
                        connectWebSocket(route)
                    } else {
                        connectTcpFallback(route)
                    }
                    transport = openedTransport
                    record("mtproto_relay_transport_connected", details = mapOf(
                        "transport" to candidate.name.lowercase(),
                        "dc" to route.dcId.toString(),
                        "stage" to "socket_or_websocket_connected",
                    ))
                    openedTransport.setReadTimeout(MTPROTO_HANDSHAKE_TIMEOUT_MS)
                    val handshakeStartedAt = android.os.SystemClock.elapsedRealtime()
                    openedTransport.send(session.relayInit)
                    record("mtproto_obfuscated2_client_init_sent", details = mapOf(
                        "transport" to candidate.name.lowercase(),
                        "dc" to route.dcId.toString(),
                        "bytes" to session.relayInit.size.toString(),
                        "stage" to "obfuscated2_client_init",
                    ))
                    record("mtproto_obfuscated2_server_handshake_wait_started", details = mapOf(
                        "transport" to candidate.name.lowercase(),
                        "dc" to route.dcId.toString(),
                        "expected_bytes" to MtProtoHandshakeInspector.HANDSHAKE_SIZE.toString(),
                        "timeout_ms" to MTPROTO_HANDSHAKE_TIMEOUT_MS.toString(),
                    ))
                    val encryptedServerHandshake = try {
                        openedTransport.receiveExactly(MtProtoHandshakeInspector.HANDSHAKE_SIZE)
                    } catch (error: Exception) {
                        record("mtproto_obfuscated2_server_handshake_failed", "WARN", mapOf(
                            "transport" to candidate.name.lowercase(),
                            "dc" to route.dcId.toString(),
                            "expected_bytes" to MtProtoHandshakeInspector.HANDSHAKE_SIZE.toString(),
                            "received_bytes" to "unknown",
                            "elapsed_ms" to (android.os.SystemClock.elapsedRealtime() - handshakeStartedAt).toString(),
                            "reason" to error.javaClass.simpleName,
                        ))
                        throw error
                    }
                    record("mtproto_obfuscated2_server_handshake_received", details = mapOf(
                        "transport" to candidate.name.lowercase(),
                        "dc" to route.dcId.toString(),
                        "bytes" to encryptedServerHandshake.size.toString(),
                        "elapsed_ms" to (android.os.SystemClock.elapsedRealtime() - handshakeStartedAt).toString(),
                    ))
                    serverHandshake = session.decryptFromTelegram(encryptedServerHandshake)
                }
                TelegramTransportId.MTPROXY -> {
                    val endpoint = mtProxyEndpoint ?: throw IOException("MTPROXY_NOT_CONFIGURED")
                    val openedProxySession = MtProxyCryptoSession.create(session.clientInit, endpoint.secretBytes())
                    proxySession = openedProxySession
                    if (openedProxySession.transport != session.clientInit.transport) {
                        throw IOException("MTPROXY_TRANSPORT_MISMATCH")
                    }
                    val openedTransport = connectMtProxy(endpoint, route)
                    transport = openedTransport
                    record("mtproto_relay_transport_connected", details = mapOf(
                        "transport" to candidate.name.lowercase(),
                        "dc" to route.dcId.toString(),
                        "stage" to "mtproxy_tcp_connected",
                        "endpoint" to endpoint.normalizedHost,
                    ))
                    openedTransport.setReadTimeout(MTPROTO_HANDSHAKE_TIMEOUT_MS)
                    val handshakeStartedAt = android.os.SystemClock.elapsedRealtime()
                    openedTransport.send(openedProxySession.proxyInit)
                    record("mtproto_obfuscated2_client_init_sent", details = mapOf(
                        "transport" to candidate.name.lowercase(),
                        "dc" to route.dcId.toString(),
                        "bytes" to openedProxySession.proxyInit.size.toString(),
                        "stage" to "mtproxy_obfuscated2_client_init",
                    ))
                    val encryptedServerHandshake = try {
                        openedTransport.receiveExactly(MtProtoHandshakeInspector.HANDSHAKE_SIZE)
                    } catch (error: Exception) {
                        record("mtproto_obfuscated2_server_handshake_failed", "WARN", mapOf(
                            "transport" to candidate.name.lowercase(),
                            "dc" to route.dcId.toString(),
                            "expected_bytes" to MtProtoHandshakeInspector.HANDSHAKE_SIZE.toString(),
                            "received_bytes" to "unknown",
                            "elapsed_ms" to (android.os.SystemClock.elapsedRealtime() - handshakeStartedAt).toString(),
                            "reason" to error.javaClass.simpleName,
                        ))
                        throw error
                    }
                    record("mtproto_obfuscated2_server_handshake_received", details = mapOf(
                        "transport" to candidate.name.lowercase(),
                        "dc" to route.dcId.toString(),
                        "bytes" to encryptedServerHandshake.size.toString(),
                        "elapsed_ms" to (android.os.SystemClock.elapsedRealtime() - handshakeStartedAt).toString(),
                    ))
                    serverHandshake = openedProxySession.decryptFromProxy(encryptedServerHandshake)
                }
            }
            if (serverHandshake.size != MtProtoHandshakeInspector.HANDSHAKE_SIZE) {
                throw IOException("INVALID_UPSTREAM_MTPROTO_HANDSHAKE")
            }
            val selectedTransport = transport ?: throw IOException("MTPROTO_TRANSPORT_NOT_OPEN")
            return SelectedRelayTransport(selectedTransport, session, serverHandshake, proxySession)
        } catch (error: Exception) {
            runCatching { transport?.close() }
            throw error
        }
    }

    private fun connectWebSocket(route: com.kotestrategyz.core.MtProtoDcRoute): RelayTransport {
        val connector = MtProtoTlsWebSocketConnector(prepareSocket, connectTimeoutMillis, eventContext = eventContext, verifyConnected = verifyConnected, resolveHost = resolveHost)
        var lastError: Exception? = null
        for (host in route.websocketHosts) {
            try { return WebSocketRelayTransport(connector.connect(host, route.websocketPath)) }
            catch (error: Exception) { lastError = error; android.util.Log.i(TAG, "Telegram WS endpoint failed: $host", error) }
        }
        throw IOException("MTPROTO_WEBSOCKET_ROUTE_FAILED", lastError)
    }

    private fun connectMtProxy(endpoint: MtProxyEndpoint, route: com.kotestrategyz.core.MtProtoDcRoute): RelayTransport {
        val addresses = try {
            resolveHost(endpoint.normalizedHost).filterIsInstance<java.net.Inet4Address>()
        } catch (error: Exception) {
            throw IOException("MTPROXY_DNS_FAILED", error)
        }
        if (addresses.isEmpty()) throw IOException("MTPROXY_NO_IPV4_ADDRESS")
        var lastError: Exception? = null
        for (address in addresses) {
            val socket = Socket()
            try {
                if (!prepareSocket(socket)) throw IOException("VPN_SOCKET_ROUTE_BIND_FAILED")
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(address, endpoint.port), connectTimeoutMillis)
                if (verifyConnected != null && !verifyConnected.invoke(socket)) {
                    throw IOException("VPN_SOCKET_LEAK_BLOCKED")
                }
                socket.soTimeout = 0
                record("mtproto_mtproxy_endpoint_connected", details = mapOf(
                    "endpoint" to endpoint.normalizedHost,
                    "address" to address.hostAddress.orEmpty(),
                    "port" to endpoint.port.toString(),
                    "dc" to route.dcId.toString(),
                ))
                return TcpRelayTransport(socket, { result ->
                    record("mtproto_mtproxy_first_byte", details = mapOf(
                        "endpoint" to endpoint.normalizedHost,
                        "dc" to route.dcId.toString(),
                        "result" to result,
                    ))
                }, TelegramTransportId.MTPROXY)
            } catch (error: Exception) {
                lastError = error
                runCatching { socket.close() }
            }
        }
        throw IOException("MTPROXY_CONNECT_FAILED", lastError)
    }

    private fun connectTcpFallback(route: com.kotestrategyz.core.MtProtoDcRoute): RelayTransport {
        record("mtproto_tcp_fallback_started", "WARN", mapOf("endpoint" to route.fallbackIpv4, "dc" to route.dcId.toString()))
        val socket = Socket()
        try {
            if (!prepareSocket(socket)) throw IOException("VPN_SOCKET_ROUTE_BIND_FAILED")
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(route.fallbackIpv4, route.port), connectTimeoutMillis)
            if (verifyConnected != null && !verifyConnected.invoke(socket)) throw IOException("VPN_SOCKET_LEAK_BLOCKED")
            socket.soTimeout = 0
            record("mtproto_tcp_fallback_connected", details = mapOf("endpoint" to route.fallbackIpv4, "dc" to route.dcId.toString(), "stage" to "connect"))
            return TcpRelayTransport(socket, { result ->
                record("mtproto_tcp_fallback_data", details = mapOf(
                    "endpoint" to route.fallbackIpv4,
                    "dc" to route.dcId.toString(),
                    "stage" to "first_byte",
                    "result" to result,
                ))
            })
        } catch (error: Exception) {
            record("mtproto_tcp_fallback_failed", "WARN", mapOf(
                "endpoint" to route.fallbackIpv4,
                "dc" to route.dcId.toString(),
                "stage" to "connect",
                "reason" to error.javaClass.simpleName,
                "detail" to (error.message ?: "no_message").take(120),
            ))
            runCatching { socket.close() }
            throw error
        }
    }

    override fun close() {
        if (!running.compareAndSet(true, false)) return
        runCatching { listener?.close() }
        listener = null
        record("mtproto_listener_stopped")
        clients.keys.forEach { runCatching { it.close() } }
        clients.clear()
        handlers.shutdownNow()
        runCatching { acceptThread?.join(1500) }
        acceptThread = null
    }

    private data class SelectedRelayTransport(
        val transport: RelayTransport,
        val session: MtProtoCryptoSession,
        val serverHandshake: ByteArray,
        val mtProxySession: MtProxyCryptoSession?,
    )

    private interface RelayTransport : Closeable {
        val isWebSocket: Boolean
        val transportId: TelegramTransportId
        fun setReadTimeout(timeoutMillis: Int)
        fun send(data: ByteArray)
        fun receiveExactly(count: Int): ByteArray
        fun receive(): ByteArray?
    }

    private class WebSocketRelayTransport(
        private val socket: MtProtoWebSocketConnection,
    ) : RelayTransport {
        private var pending = ByteArray(0)
        override val isWebSocket = true
        override val transportId = TelegramTransportId.WSS
        override fun setReadTimeout(timeoutMillis: Int) = socket.setReadTimeout(timeoutMillis)
        override fun send(data: ByteArray) = socket.sendBinary(data)
        override fun receiveExactly(count: Int): ByteArray {
            require(count > 0)
            val collected = java.io.ByteArrayOutputStream(count)
            while (collected.size() < count) {
                val chunk = receive() ?: throw IOException("MTPROTO_RELAY_EOF")
                val needed = count - collected.size()
                collected.write(chunk, 0, minOf(needed, chunk.size))
                if (chunk.size > needed) pending = chunk.copyOfRange(needed, chunk.size)
            }
            return collected.toByteArray()
        }
        override fun receive(): ByteArray? {
            if (pending.isNotEmpty()) {
                val chunk = pending
                pending = ByteArray(0)
                return chunk
            }
            return socket.receiveMessage()
        }
        override fun close() = socket.close()
    }

    private class TcpRelayTransport(
        private val socket: Socket,
        private val onFirstByte: (String) -> Unit,
        override val transportId: TelegramTransportId = TelegramTransportId.NATIVE_TCP,
    ) : RelayTransport {
        private val firstByteReported = AtomicBoolean(false)
        override val isWebSocket = false
        override fun setReadTimeout(timeoutMillis: Int) {
            socket.soTimeout = timeoutMillis
        }
        override fun send(data: ByteArray) {
            socket.getOutputStream().write(data)
            socket.getOutputStream().flush()
        }
        override fun receiveExactly(count: Int): ByteArray {
            val result = ByteArray(count)
            val input = socket.getInputStream()
            val startedAt = android.os.SystemClock.elapsedRealtime()
            var offset = 0
            try {
                while (offset < count) {
                    val read = input.read(result, offset, count - offset)
                    if (read < 0) throw IOException("MTPROTO_RELAY_EOF")
                    if (read == 0) continue
                    offset += read
                    if (firstByteReported.compareAndSet(false, true)) {
                        onFirstByte("first_byte_received_${offset}_of_${count}")
                    }
                }
            } catch (error: java.net.SocketTimeoutException) {
                onFirstByte("timeout_${offset}_of_${count}_after_${android.os.SystemClock.elapsedRealtime() - startedAt}ms")
                throw error
            }
            return result
        }
        override fun receive(): ByteArray? {
            val buffer = ByteArray(16 * 1024)
            val count = socket.getInputStream().read(buffer)
            if (firstByteReported.compareAndSet(false, true)) onFirstByte(if (count < 0) "eof" else if (count == 0) "empty" else "received")
            return if (count < 0) null else buffer.copyOf(count)
        }
        override fun close() = socket.close()
    }

    private fun record(event: String, level: String = "INFO", details: Map<String, String> = emptyMap()) {
        eventContext?.let { KszEventLog.record(it, event, level, details) }
    }

    companion object {
        private const val TAG = "KSZ-MTProto"
        private const val TCP_FALLBACK_DELAY_MS = 2_000L
        private const val MTPROTO_HANDSHAKE_TIMEOUT_MS = 8_000
    }
}
