package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ServiceEngineRegistryTest {
    @Test
    fun serviceLifecycleIsIndependent() {
        val registry = ServiceEngineRegistry()
        val youtube = registry.beginStart(ServiceId.YOUTUBE, "yt-a")
        val telegram = registry.beginStart(ServiceId.TELEGRAM, "tg-a")

        assertTrue(registry.markRunning(ServiceId.YOUTUBE, youtube.generation))
        assertTrue(registry.markFailed(ServiceId.TELEGRAM, telegram.generation, "probe failed"))

        assertEquals(EngineLifecycle.RUNNING, registry.snapshot(ServiceId.YOUTUBE).lifecycle)
        assertEquals(EngineLifecycle.FAILED, registry.snapshot(ServiceId.TELEGRAM).lifecycle)
    }

    @Test
    fun staleCallbacksCannotChangeReplacementInstance() {
        val registry = ServiceEngineRegistry()
        val old = registry.beginStart(ServiceId.DISCORD, "discord-old")
        val replacement = registry.beginStart(ServiceId.DISCORD, "discord-new")

        assertFalse(registry.markRunning(ServiceId.DISCORD, old.generation))
        assertFalse(registry.markFailed(ServiceId.DISCORD, old.generation, "late failure"))
        assertTrue(registry.markRunning(ServiceId.DISCORD, replacement.generation))
        assertEquals("discord-new", registry.snapshot(ServiceId.DISCORD).profileId)
    }

    @Test
    fun stopLifecycleClearsProfile() {
        val registry = ServiceEngineRegistry()
        val state = registry.beginStart(ServiceId.YOUTUBE, "yt-a")
        registry.markRunning(ServiceId.YOUTUBE, state.generation)

        assertTrue(registry.beginStop(ServiceId.YOUTUBE, state.generation))
        assertTrue(registry.markStopped(ServiceId.YOUTUBE, state.generation))
        assertEquals(EngineLifecycle.STOPPED, registry.snapshot(ServiceId.YOUTUBE).lifecycle)
        assertEquals(null, registry.snapshot(ServiceId.YOUTUBE).profileId)
    }
}
