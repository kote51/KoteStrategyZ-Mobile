#!/usr/bin/env python3
"""Patch ByeDPI's proxy/service lifecycle to make start/stop idempotent."""
from pathlib import Path
import sys

root = Path(sys.argv[1])
proxy = root / "app/src/main/java/io/github/dovecoteescapee/byedpi/core/ByeDpiProxy.kt"
service = root / "app/src/main/java/io/github/dovecoteescapee/byedpi/services/ByeDpiVpnService.kt"

def replace_once(path: Path, old: str, new: str, label: str) -> None:
    source = path.read_text(encoding="utf-8")
    if source.count(old) != 1:
        raise SystemExit(f"Expected exactly one {label} in {path}; refusing unsafe patch")
    path.write_text(source.replace(old, new, 1), encoding="utf-8")

replace_once(proxy,
"""    private val mutex = Mutex()
    private var fd = -1

    suspend fun startProxy(preferences: ByeDpiProxyPreferences): Int {
        val fd = createSocket(preferences)
        if (fd < 0) {
            return -1 // TODO: should be error code
        }
        return jniStartProxy(fd)
    }
""",
"""    private val mutex = Mutex()
    @Volatile private var fd = -1

    /** Socket ownership is released whenever the native event loop exits. */
    fun isRunning(): Boolean = fd >= 0

    suspend fun startProxy(preferences: ByeDpiProxyPreferences): Int {
        val socketFd = createSocket(preferences)
        if (socketFd < 0) return -1
        return try {
            jniStartProxy(socketFd)
        } finally {
            mutex.withLock {
                if (fd == socketFd) fd = -1
            }
        }
    }
""", "proxy start/fd lifecycle")

replace_once(proxy,
"""        mutex.withLock {
            if (fd < 0) {
                throw IllegalStateException("Proxy is not running")
            }

            val result = jniStopProxy(fd)
            if (result == 0) {
                fd = -1
            }
            return result
        }
""",
"""        mutex.withLock {
            val activeFd = fd
            // Stop is intentionally idempotent: service recovery may race with
            // native-loop completion, but must never retain a stale descriptor.
            if (activeFd < 0) return 0
            val result = jniStopProxy(activeFd)
            if (result == 0 && fd == activeFd) fd = -1
            return result
        }
""", "idempotent proxy stop")

replace_once(service,
"""        try {
            mutex.withLock {
                startProxy()
                startTun2Socks()
            }
""",
"""        try {
            mutex.withLock {
                // START intents can be delivered more than once. Treat an
                // already-owned proxy/TUN as the same session, not a second start.
                if (proxyJob?.isActive == true || tunFd != null || byeDpiProxy.isRunning()) {
                    Log.w(TAG, "Ignoring duplicate start: proxy/TUN session already exists")
                    return
                }
                startProxy()
                startTun2Socks()
            }
""", "serialized duplicate service start")

replace_once(service,
"""                    if (!stopping) {
                        stop()
                        updateStatus(ServiceStatus.Disconnected)
                    }
""",
"""                    if (!stopping) {
                        // Do not call stop() from proxyJob itself: stopProxy()
                        // joins that job and would self-join. Schedule teardown
                        // after this native-loop coroutine has returned.
                        lifecycleScope.launch { stop() }
                    }
""", "avoid proxy job self-join")

replace_once(service,
"""        if (proxyJob != null) {
            Log.w(TAG, "Proxy fields not null")
            throw IllegalStateException("Proxy fields not null")
        }
""",
"""        if (proxyJob?.isActive == true || byeDpiProxy.isRunning()) {
            Log.w(TAG, "Proxy already owned by the current VPN session")
            return
        }
        if (proxyJob != null) proxyJob = null
""", "idempotent service proxy start")

replace_once(service,
"""        if (status == ServiceStatus.Disconnected) {
            Log.w(TAG, "Proxy already disconnected")
            return
        }

        byeDpiProxy.stopProxy()
        proxyJob?.join() ?: throw IllegalStateException("ProxyJob field null")
        proxyJob = null
""",
"""        // Do not use the UI status as an ownership test: a native proxy can
        // still own its listening socket while status is Disconnected/Failed.
        if (byeDpiProxy.isRunning()) {
            val result = byeDpiProxy.stopProxy()
            if (result != 0) Log.w(TAG, "Native proxy stop returned $result")
        }
        proxyJob?.join()
        proxyJob = null
""", "stop based on native ownership rather than stale status")

print("ByeDPI lifecycle patch applied")
