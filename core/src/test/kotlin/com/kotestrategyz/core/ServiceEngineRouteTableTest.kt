package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ServiceEngineRouteTableTest {
    private fun running(service: ServiceId, profile: String, generation: Long) =
        ServiceEngineState(service, EngineLifecycle.RUNNING, profile, generation)

    @Test
    fun classifiedFlowsUseOnlyTheirOwnServiceEndpoint() {
        val table = ServiceEngineRouteTable()
        assertTrue(table.publish(running(ServiceId.YOUTUBE, "yt-fast", 1), "127.0.0.1", 18101))
        assertTrue(table.publish(running(ServiceId.DISCORD, "dc-stable", 1), "127.0.0.1", 18102))
        assertTrue(table.publish(running(ServiceId.TELEGRAM, "tg-direct", 1), "127.0.0.1", 18103))

        val youtube = table.resolve(PacketClassification(ServiceId.YOUTUBE, "youtube.com"))
        val discord = table.resolve(PacketClassification(ServiceId.DISCORD, "discord.com"))
        val telegram = table.resolve(PacketClassification(ServiceId.TELEGRAM, "telegram.org"))

        assertEquals(EngineRouteStatus.SERVICE_ENGINE, youtube.status)
        assertEquals(18101, youtube.endpoint?.port)
        assertEquals(18102, discord.endpoint?.port)
        assertEquals(18103, telegram.endpoint?.port)
        assertEquals("tg-direct", telegram.endpoint?.profileId)
    }

    @Test
    fun dnsClassifiedQuicFlowsResolveToTheMatchingServiceEndpoint() {
        val table = ServiceEngineRouteTable()
        assertTrue(table.publish(running(ServiceId.YOUTUBE, "yt-quic", 1), "127.0.0.1", 18101))
        val quic = PacketClassification(
            service = ServiceId.YOUTUBE,
            hostname = null,
            trafficKind = PacketTrafficKind.QUIC_INITIAL,
        )

        val decision = table.resolve(quic)

        assertEquals(EngineRouteStatus.SERVICE_ENGINE, decision.status)
        assertEquals(ServiceId.YOUTUBE, decision.requestedService)
        assertEquals(18101, decision.endpoint?.port)
    }

    @Test
    fun unknownAndNotReadyServicesUseOnlyExplicitSafeDefault() {
        val table = ServiceEngineRouteTable()
        assertTrue(table.publishSafeDefault("127.0.0.1", 18080, "legacy", 1))

        val unknown = table.resolve(PacketClassification(null, null))
        val notReady = table.resolve(PacketClassification(ServiceId.TELEGRAM, "telegram.org"))

        assertEquals(EngineRouteStatus.SAFE_DEFAULT_UNKNOWN_SERVICE, unknown.status)
        assertEquals(EngineRouteStatus.SAFE_DEFAULT_ENGINE_NOT_READY, notReady.status)
        assertEquals(18080, notReady.endpoint?.port)
        assertNull(table.resolve(PacketClassification(null, null)).requestedService)
    }

    @Test
    fun missingServiceRouteNeverFallsThroughToAnotherServiceEngine() {
        val table = ServiceEngineRouteTable()
        assertTrue(table.publish(running(ServiceId.DISCORD, "dc", 1), "127.0.0.1", 18102))

        val decision = table.resolve(PacketClassification(ServiceId.TELEGRAM, "telegram.org"))

        assertEquals(EngineRouteStatus.NO_ROUTE_AVAILABLE, decision.status)
        assertNull(decision.endpoint)
    }

    @Test
    fun staleGenerationCannotReplaceOrRemoveNewEndpoint() {
        val table = ServiceEngineRouteTable()
        assertTrue(table.publish(running(ServiceId.YOUTUBE, "new", 2), "127.0.0.1", 18102))
        assertFalse(table.publish(running(ServiceId.YOUTUBE, "old", 1), "127.0.0.1", 18101))
        assertFalse(table.remove(ServiceId.YOUTUBE, 1))
        assertEquals(18102, table.resolve(PacketClassification(ServiceId.YOUTUBE, null)).endpoint?.port)
    }

    @Test
    fun endpointMustBeLoopbackAndRunning() {
        val table = ServiceEngineRouteTable()
        assertFalse(table.publish(running(ServiceId.YOUTUBE, "yt", 1), "192.0.2.10", 18101))
        assertFalse(table.publish(running(ServiceId.YOUTUBE, "yt", 1).copy(lifecycle = EngineLifecycle.STARTING), "127.0.0.1", 18101))
        assertTrue(table.snapshot().isEmpty())
    }

    @Test
    fun clearRemovesAllServiceAndFallbackRoutes() {
        val table = ServiceEngineRouteTable()
        assertTrue(table.publish(running(ServiceId.YOUTUBE, "yt", 1), "127.0.0.1", 18101))
        assertTrue(table.publishSafeDefault("127.0.0.1", 18080, "legacy", 1))

        table.clear()

        assertTrue(table.snapshot().isEmpty())
        assertEquals(EngineRouteStatus.NO_ROUTE_AVAILABLE, table.resolve(PacketClassification(null, null)).status)
    }
}
