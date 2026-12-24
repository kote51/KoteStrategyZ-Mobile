package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AwgInterfaceConfigEditorTest {
    private val config = "[Interface]\nPrivateKey = REDACTED\nAddress = 10.0.0.2/32\nDNS = 1.1.1.1\n\n[Peer]\nPublicKey = REDACTED\nAllowedIPs = 0.0.0.0/0, ::/0\n"

    @Test fun replacesBothExistingApplicationFilterDirectivesOnlyInInterfaceSection() {
        val input = config.replace("DNS = 1.1.1.1", "DNS = 1.1.1.1\nIncludedApplications = old.one\nExcludedApplications = old.two")
        val output = AwgInterfaceConfigEditor.replaceApplicationFilter(input, true, setOf("org.example.app", "com.example.chat"))
        assertTrue(output.contains("IncludedApplications = com.example.chat, org.example.app"))
        assertFalse(output.contains("ExcludedApplications"))
        assertTrue(output.contains("AllowedIPs = 0.0.0.0/0, ::/0"))
        assertTrue(output.contains("PrivateKey = REDACTED"))
    }

    @Test fun writesExcludeModeAndPreservesCrlfAndTrailingNewlines() {
        val input = config.replace("\n", "\r\n") + "\r\n"
        val output = AwgInterfaceConfigEditor.replaceApplicationFilter(input, false, setOf("org.example.app"))
        assertTrue(output.contains("ExcludedApplications = org.example.app"))
        assertTrue(output.contains("\r\n"))
        assertTrue(output.endsWith("\r\n\r\n"))
    }

    @Test fun rejectsEmptyInvalidAndOversizedPackageSets() {
        val empty = runCatching { AwgInterfaceConfigEditor.replaceApplicationFilter(config, true, emptySet()) }
        assertEquals("APP_SPLIT_SELECTION_EMPTY", empty.exceptionOrNull()?.message)
        val invalid = runCatching { AwgInterfaceConfigEditor.replaceApplicationFilter(config, true, setOf("not a package")) }
        assertEquals("APP_SPLIT_PACKAGE_INVALID", invalid.exceptionOrNull()?.message)
        val large = (1..4097).map { "org.example.app$it" }.toSet()
        val oversized = runCatching { AwgInterfaceConfigEditor.replaceApplicationFilter(config, true, large) }
        assertEquals("APP_SPLIT_SELECTION_TOO_LARGE", oversized.exceptionOrNull()?.message)
    }

    @Test fun rejectsMissingInterfaceSection() {
        val result = runCatching {
            AwgInterfaceConfigEditor.replaceApplicationFilter("[Peer]\nPublicKey = REDACTED", true, setOf("org.example.app"))
        }
        assertEquals("AWG_INTERFACE_SECTION_MISSING", result.exceptionOrNull()?.message)
    }
}
