package com.kotestrategyz.core

/**
 * Pure scheduling policy for the MTProto relay watchdog.
 *
 * Active Telegram clients receive responsive route/health checks. While idle,
 * periodic work backs off to reduce CPU wakeups and mobile-radio activity.
 * Network callbacks and explicit recovery remain independent immediate triggers.
 */
object MtProtoRelayPowerPolicy {
    const val ACTIVE_LOOP_DELAY_MS = 2_000L
    const val IDLE_LOOP_DELAY_MS = 5_000L
    const val ACTIVE_ROUTE_MODE_CHECK_MS = 2_000L
    const val IDLE_ROUTE_MODE_CHECK_MS = 5_000L
    const val ACTIVE_AUTO_ROUTE_CHECK_MS = 5_000L
    const val IDLE_AUTO_ROUTE_CHECK_MS = 15_000L
    const val ACTIVE_HEALTH_PROBE_INTERVAL_MS = 30_000L
    const val IDLE_HEALTH_PROBE_INTERVAL_MS = 120_000L

    fun loopDelayMs(activeClients: Int): Long =
        if (activeClients > 0) ACTIVE_LOOP_DELAY_MS else IDLE_LOOP_DELAY_MS

    fun routeModeCheckIntervalMs(activeClients: Int): Long =
        if (activeClients > 0) ACTIVE_ROUTE_MODE_CHECK_MS else IDLE_ROUTE_MODE_CHECK_MS

    fun autoRouteCheckIntervalMs(activeClients: Int): Long =
        if (activeClients > 0) ACTIVE_AUTO_ROUTE_CHECK_MS else IDLE_AUTO_ROUTE_CHECK_MS

    fun healthProbeIntervalMs(activeClients: Int): Long =
        if (activeClients > 0) ACTIVE_HEALTH_PROBE_INTERVAL_MS else IDLE_HEALTH_PROBE_INTERVAL_MS
}
