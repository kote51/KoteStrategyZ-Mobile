package com.kotestrategyz.android

import io.github.dovecoteescapee.byedpi.core.ByeDpiProxy
import io.github.dovecoteescapee.byedpi.core.ByeDpiProxyCmdPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Narrow API boundary between KSZ worker lifecycle and the selected native DPI engine.
 * v1.8.3 is the default; the legacy adapter remains available for an explicit rollback.
 */
internal interface KSZByeDpiProxy {
    suspend fun startProxy(args: Array<String>): Int
    suspend fun stopProxy(): Int
}

internal object KSZByeDpiProxyFactory {
    fun create(): KSZByeDpiProxy = ByeByeDpiV183Adapter()
    fun createLegacy(): KSZByeDpiProxy = LegacyByeDpiProxyAdapter()
}

/**
 * v1.8.3 runs the native event loop synchronously. Each KSZ engine component
 * has a dedicated Android process, so native process-global state is isolated
 * by service; stop signals the listener and the caller joins the start job.
 * One process owns one native worker; the service host joins the start job after stop.
 */
private class ByeByeDpiV183Adapter : KSZByeDpiProxy {
    override suspend fun startProxy(args: Array<String>): Int =
        withContext(Dispatchers.IO) { KSZByeByeDpiNative.startProxy(args) }

    override suspend fun stopProxy(): Int =
        withContext(Dispatchers.IO) { KSZByeByeDpiNative.stopProxy() }
}

private class LegacyByeDpiProxyAdapter : KSZByeDpiProxy {
    private val delegate = ByeDpiProxy()

    override suspend fun startProxy(args: Array<String>): Int =
        delegate.startProxy(ByeDpiProxyCmdPreferences(args))

    override suspend fun stopProxy(): Int = delegate.stopProxy()
}
