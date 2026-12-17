package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals

class AwgHandshakePollPolicyTest {
    @Test fun retryIntervalsBackOffAndThenRemainBounded() {
        assertEquals(1_000L, AwgHandshakePollPolicy.nextDelayMillis(0, 30_000L))
        assertEquals(2_000L, AwgHandshakePollPolicy.nextDelayMillis(1, 30_000L))
        assertEquals(4_000L, AwgHandshakePollPolicy.nextDelayMillis(2, 30_000L))
        assertEquals(8_000L, AwgHandshakePollPolicy.nextDelayMillis(3, 30_000L))
        assertEquals(8_000L, AwgHandshakePollPolicy.nextDelayMillis(20, 30_000L))
    }

    @Test fun retryNeverSchedulesPastTheExistingDeadline() {
        assertEquals(500L, AwgHandshakePollPolicy.nextDelayMillis(3, 500L))
        assertEquals(0L, AwgHandshakePollPolicy.nextDelayMillis(3, 0L))
        assertEquals(0L, AwgHandshakePollPolicy.nextDelayMillis(3, -1L))
    }

    @Test fun earlierAttemptsRemainMoreResponsive() {
        val delays = (0..5).map { AwgHandshakePollPolicy.nextDelayMillis(it, 30_000L) }
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 8_000L, 8_000L), delays)
    }
}
