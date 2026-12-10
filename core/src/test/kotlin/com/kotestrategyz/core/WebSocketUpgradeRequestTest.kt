package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WebSocketUpgradeRequestTest {
    @Test
    fun buildsHttpUpgradeWithRealCrLfTerminators() {
        val request = WebSocketUpgradeRequest.buildUpgradeRequest(
            path = "/apiws",
            host = "kws2.web.telegram.org",
            key = "dGhlIHNhbXBsZSBub25jZQ==",
        )

        assertTrue(request.contains("\r\n\r\n"))
        assertTrue(request.startsWith("GET /apiws HTTP/1.1\r\n"))
        assertFalse(request.contains('\\\\'))
    }
}
