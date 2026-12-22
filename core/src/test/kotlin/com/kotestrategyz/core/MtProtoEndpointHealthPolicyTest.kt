package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MtProtoEndpointHealthPolicyTest {
    private class VirtualClock(var now: Long = 0L) {
        fun advance(ms: Long) { now += ms }
    }

    private fun key(
        network: String = "wifi-generation-1",
        dc: Int = 4,
        ip: String = "149.154.167.91",
        stage: String = MtProtoEndpointKey.TCP_CONNECT_STAGE,
    ) = MtProtoEndpointKey(
        networkGeneration = network,
        dcId = dc,
        transport = TelegramTransportId.NATIVE_TCP,
        hostname = "telegram-dc$dc",
        address = ip,
        stage = stage,
    )

    @Test
    fun thresholdIsPerNetworkDcTransportHostIpAndStage() {
        val clock = VirtualClock()
        val policy = MtProtoEndpointHealthPolicy(nowMs = { clock.now })
        val target = key()
        repeat(3) { policy.recordFailure(target, MtProtoEndpointFailureKind.TCP_CONNECT_TIMEOUT) }

        assertTrue(policy.isCoolingDown(target))
        assertFalse(policy.isCoolingDown(key(ip = "149.154.167.99")))
        assertFalse(policy.isCoolingDown(key(dc = 2)))
        assertFalse(policy.isCoolingDown(key(network = "cell-generation-1")))
    }

    @Test
    fun threeRemoteConnectFailuresOpenBoundedCooldownAndItExpires() {
        val clock = VirtualClock()
        val policy = MtProtoEndpointHealthPolicy(nowMs = { clock.now })
        val target = key()
        repeat(2) {
            policy.recordFailure(target, MtProtoEndpointFailureKind.TCP_CONNECT_TIMEOUT)
            clock.advance(1_000L)
        }
        val opened = policy.recordFailure(target, MtProtoEndpointFailureKind.TCP_CONNECT_TIMEOUT)
        assertEquals(3, opened.consecutiveFailures)
        assertEquals(25_000L, opened.remainingCooldownMs)

        clock.advance(119_999L)
        assertEquals(1L, policy.remainingCooldownMs(target))
        clock.advance(1L)
        assertEquals(0L, policy.remainingCooldownMs(target))
        assertFalse(policy.isCoolingDown(target))
    }

    @Test
    fun cooldownAllowsOneRecoveryProbeEveryTenSeconds() {
        val clock = VirtualClock()
        val policy = MtProtoEndpointHealthPolicy(nowMs = { clock.now })
        val target = key()
        repeat(3) { policy.recordFailure(target, MtProtoEndpointFailureKind.TCP_CONNECT_TIMEOUT) }

        assertFalse(policy.shouldProbeDuringCooldown(target))
        clock.advance(10_000L)
        assertTrue(policy.shouldProbeDuringCooldown(target))
        assertFalse(policy.shouldProbeDuringCooldown(target))
        clock.advance(10_000L)
        assertTrue(policy.shouldProbeDuringCooldown(target))
        clock.advance(5_000L)
        assertEquals(0L, policy.remainingCooldownMs(target))
    }

    @Test
    fun connectionRefusedDoesNotPoisonEndpointNegativeCache() {
        val clock = VirtualClock()
        val policy = MtProtoEndpointHealthPolicy(nowMs = { clock.now })
        val target = key()
        repeat(5) { policy.recordFailure(target, MtProtoEndpointFailureKind.TCP_CONNECTION_REFUSED) }
        assertEquals(0, policy.snapshot(target).consecutiveFailures)
        assertFalse(policy.isCoolingDown(target))
    }

    @Test
    fun localBindingAndHandoverFailuresNeverPoisonRemoteEndpoint() {
        val clock = VirtualClock()
        val policy = MtProtoEndpointHealthPolicy(nowMs = { clock.now })
        val target = key()
        repeat(5) {
            policy.recordFailure(target, MtProtoEndpointFailureKind.LOCAL_BIND_FAILURE)
            policy.recordFailure(target, MtProtoEndpointFailureKind.SOURCE_VERIFICATION_FAILURE)
            policy.recordFailure(target, MtProtoEndpointFailureKind.NETWORK_CHANGED)
            policy.recordFailure(target, MtProtoEndpointFailureKind.CANCELLED)
        }
        assertEquals(0, policy.snapshot(target).consecutiveFailures)
        assertFalse(policy.isCoolingDown(target))
    }

    @Test
    fun failureWindowExpiresBeforeThresholdAndSuccessClearsFailures() {
        val clock = VirtualClock()
        val policy = MtProtoEndpointHealthPolicy(nowMs = { clock.now })
        val target = key()
        policy.recordFailure(target, MtProtoEndpointFailureKind.TCP_CONNECT_TIMEOUT)
        clock.advance(60_001L)
        val afterWindow = policy.recordFailure(target, MtProtoEndpointFailureKind.TCP_CONNECT_TIMEOUT)
        assertEquals(1, afterWindow.consecutiveFailures)

        val recovered = policy.recordConnectSuccess(target, latencyMs = 450L)
        assertEquals(0, recovered.consecutiveFailures)
        assertEquals(0L, recovered.remainingCooldownMs)
        assertEquals(450L, recovered.ewmaConnectLatencyMs)
    }

    @Test
    fun adaptiveConnectTimeoutUsesEwmaAndStaysWithinBounds() {
        val clock = VirtualClock()
        val policy = MtProtoEndpointHealthPolicy(nowMs = { clock.now })
        val target = key()
        assertEquals(3_000, policy.connectTimeoutMillis(target))

        policy.recordConnectSuccess(target, latencyMs = 500L)
        policy.recordConnectSuccess(target, latencyMs = 500L)
        assertEquals(3_000, policy.connectTimeoutMillis(target))
        policy.recordConnectSuccess(target, latencyMs = 500L)
        assertEquals(1_750, policy.connectTimeoutMillis(target))

        repeat(3) { policy.recordConnectSuccess(target, latencyMs = 10_000L) }
        assertEquals(8_000, policy.connectTimeoutMillis(target))

        val fastTarget = key(ip = "149.154.167.99")
        repeat(3) { policy.recordConnectSuccess(fastTarget, latencyMs = 1L) }
        assertEquals(1_500, policy.connectTimeoutMillis(fastTarget))
    }

    @Test
    fun onlyTcpConnectStageContributesToTcpEndpointThreshold() {
        val clock = VirtualClock()
        val policy = MtProtoEndpointHealthPolicy(nowMs = { clock.now })
        val tlsKey = key(stage = "tls_handshake")
        repeat(4) {
            policy.recordFailure(tlsKey, MtProtoEndpointFailureKind.TCP_CONNECT_TIMEOUT)
        }
        assertEquals(0, policy.snapshot(tlsKey).consecutiveFailures)
        assertFalse(policy.isCoolingDown(tlsKey))
    }

    @Test
    fun successfulTcpConnectDoesNotClaimProtocolHealth() {
        val clock = VirtualClock()
        val policy = MtProtoEndpointHealthPolicy(nowMs = { clock.now })
        val target = key()
        val snapshot = policy.recordConnectSuccess(target, latencyMs = 200L)
        assertEquals(200L, snapshot.ewmaConnectLatencyMs)
        assertFalse(
            TelegramTransportPolicy.isEndToEndHealthy(
                TelegramTransportAttempt(
                    transport = TelegramTransportId.NATIVE_TCP,
                    stage = TelegramTransportStage.TCP_CONNECTED,
                    outcome = TelegramTransportOutcome.CONNECTED,
                    durationMs = 200L,
                ),
            ),
        )
    }
}
