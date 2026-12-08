package com.kotestrategyz.android

import android.content.Context
import android.net.VpnService
import android.os.SystemClock
import com.kotestrategyz.core.VpnConfigParser
import io.github.dovecoteescapee.byedpi.services.ServiceManager
import io.github.dovecoteescapee.byedpi.services.appStatus
import io.github.dovecoteescapee.byedpi.data.AppStatus
import org.amnezia.awg.backend.GoBackend
import org.amnezia.awg.backend.Tunnel
import org.amnezia.awg.config.Config
import java.io.BufferedReader
import java.io.StringReader

/**
 * Adapter over the official AmneziaWG Android userspace backend.
 *
 * The AWG backend owns the single Android VpnService tunnel while connected.
 * The ByeDPI VpnService must therefore be stopped first; simultaneous TUN
 * instances are deliberately not attempted.
 */
object AmneziaWgController {
    private const val MAX_CONFIG_CHARS = 256 * 1024
    private const val BYEDPI_STOP_TIMEOUT_MS = 15_000L
    private const val STOP_POLL_INTERVAL_MS = 100L
    private val lock = Any()
    @Volatile private var backend: GoBackend? = null
    @Volatile private var state: Tunnel.State = Tunnel.State.DOWN

    private val tunnel = object : Tunnel {
        override fun getName(): String = "kszawg"
        override fun onStateChange(newState: Tunnel.State) {
            state = newState
        }
    }

    fun authorizationIntent(context: Context) = VpnService.prepare(context)

    fun isRunning(): Boolean = synchronized(lock) {
        val current = backend ?: return@synchronized false
        runCatching { current.getState(tunnel) == Tunnel.State.UP }.getOrDefault(false)
    }

    /**
     * Returns the backend's last-handshake Unix timestamp in seconds.
     * Values -1/-2/-3 retain the upstream backend's parse/error/inactive meanings;
     * zero means the peer has not completed a handshake yet.
     */
    fun lastHandshakeEpochSeconds(): Long = synchronized(lock) {
        val current = backend ?: return@synchronized -3L
        runCatching { current.getLastHandshake(tunnel) }.getOrDefault(-2L)
    }

    /** Must be called off the main thread after VpnService authorization. */
    fun connect(context: Context, configText: String) = synchronized(lock) {
        require(configText.isNotBlank() && configText.length <= MAX_CONFIG_CHARS) {
            "AWG_CONFIG_SIZE_INVALID"
        }
        check(VpnService.prepare(context) == null) { "VPN_PERMISSION_REQUIRED" }

        // Validate the protocol and reject ordinary WireGuard profiles here.
        val portable = VpnConfigParser.parse(configText)
        check(portable.isValid) { portable.errors.joinToString("; ") }
        check(portable.summary?.protocol == com.kotestrategyz.core.VpnProtocol.AMNEZIA_WG) {
            "AMNEZIAWG_CONFIG_REQUIRED"
        }

        // The official parser understands the full AWG 3.1 configuration grammar.
        val config = Config.parse(BufferedReader(StringReader(configText)))

        // Android permits one active VpnService TUN per app/user. Stop either
        // KSZ mode and wait for its own service status to confirm teardown.
        stopByeDpiAndAwait(context.applicationContext)

        val activeBackend = backend ?: GoBackend(context.applicationContext).also { backend = it }
        check(activeBackend.getState(tunnel) != Tunnel.State.UP) {
            "AMNEZIAWG_ALREADY_RUNNING"
        }
        try {
            activeBackend.setState(tunnel, Tunnel.State.UP, config)
            check(activeBackend.getState(tunnel) == Tunnel.State.UP && state == Tunnel.State.UP) {
                "AMNEZIAWG_DID_NOT_START"
            }
        } catch (error: Exception) {
            // A backend exception can occur after VPN establishment (for
            // example while protecting sockets). Never leave a half-started TUN.
            runCatching {
                if (activeBackend.getState(tunnel) == Tunnel.State.UP) {
                    activeBackend.setState(tunnel, Tunnel.State.DOWN, null)
                }
            }.onFailure { cleanupError ->
                error.addSuppressed(cleanupError)
            }
            state = Tunnel.State.DOWN
            throw error
        }
    }

    /**
     * ServiceManager.stop() is asynchronous: it only dispatches STOP_ACTION.
     * Do not start a second VPN until ByeDPI has released its TUN descriptor.
     */
    private fun stopByeDpiAndAwait(context: Context) {
        if (appStatus.first != AppStatus.Running) return

        ServiceManager.stop(context)
        val deadline = SystemClock.elapsedRealtime() + BYEDPI_STOP_TIMEOUT_MS
        while (appStatus.first == AppStatus.Running &&
            SystemClock.elapsedRealtime() < deadline
        ) {
            SystemClock.sleep(STOP_POLL_INTERVAL_MS)
        }
        check(appStatus.first != AppStatus.Running) {
            "BYEDPI_STOP_TIMEOUT"
        }
    }

    /** Must be called off the main thread. */
    fun disconnect() = synchronized(lock) {
        val activeBackend = backend ?: return@synchronized
        if (runCatching { activeBackend.getState(tunnel) == Tunnel.State.UP }.getOrDefault(false)) {
            activeBackend.setState(tunnel, Tunnel.State.DOWN, null)
        }
        state = Tunnel.State.DOWN
    }
}
