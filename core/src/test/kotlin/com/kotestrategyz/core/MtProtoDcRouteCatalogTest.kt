package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MtProtoDcRouteCatalogTest {
    @Test
    fun mapsPrimaryAndMediaWebSocketHosts() {
        assertEquals(
            listOf("kws4.web.telegram.org", "kws4-1.web.telegram.org"),
            MtProtoDcRouteCatalog.route(4, false)?.websocketHosts,
        )
        assertEquals(
            listOf("kws4-1.web.telegram.org", "kws4.web.telegram.org"),
            MtProtoDcRouteCatalog.route(4, true)?.websocketHosts,
        )
    }

    @Test
    fun exposesDc2FrontendIpCrossTestMatrix() {
        assertEquals(
            listOf("149.154.174.100", "149.154.170.100", "149.154.167.99"),
            MtProtoDcRouteCatalog.route(2, false)?.websocketIpv4Candidates,
        )
    }

    @Test
    fun mapsSpecialCdnDcAndRejectsUnknownDc() {
        val cdn = MtProtoDcRouteCatalog.route(203, true)
        assertEquals("91.105.192.100", cdn?.fallbackIpv4)
        assertEquals("kws2-1.web.telegram.org", cdn?.websocketHosts?.first())
        assertNull(MtProtoDcRouteCatalog.route(99, false))
    }
}
