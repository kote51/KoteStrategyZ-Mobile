package com.kotestrategyz.core

/**
 * Bounded backoff for confirming a fresh AmneziaWG peer handshake after
 * an underlay handover. The caller retains the absolute deadline and
 * generation fence; this policy only spaces repeat observations.
 */
object AwgHandshakePollPolicy {
    const val FIRST_RETRY_DELAY_MS = 1_000L
    const val SECOND_RETRY_DELAY_MS = 2_000L
    const val THIRD_RETRY_DELAY_MS = 4_000L
    const val MAX_RETRY_DELAY_MS = 8_000L

    fun nextDelayMillis(attempt: Int, remainingMillis: Long): Long {
        if (remainingMillis <= 0L) return 0L
        val interval = when {
            attempt <= 0 -> FIRST_RETRY_DELAY_MS
            attempt == 1 -> SECOND_RETRY_DELAY_MS
            attempt == 2 -> THIRD_RETRY_DELAY_MS
            else -> MAX_RETRY_DELAY_MS
        }
        return minOf(interval, remainingMillis)
    }
}
