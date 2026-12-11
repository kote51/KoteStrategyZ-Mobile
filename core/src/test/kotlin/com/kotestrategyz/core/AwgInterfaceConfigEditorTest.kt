package com.kotestrategyz.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AwgInterfaceConfigEditorTest {
    private val source = """
        [Interface]
        PrivateKey = private-key-placeholder
        Address = 10.0.0.2/32
        DNS = 10.0.0.1
        IncludedApplications = old.app
        ExcludedApplications = stale.app

        [Peer]
        PublicKey = peer-key-placeholder
        AllowedIPs = 0.0.0.0/0
    """.trimIndent() + "\n"

    @Test
    fun includeOnlyReplacesBothAppDirectivesAndPreservesPeerSection() {
        val edited = AwgInterfaceConfigEditor.replaceApplicationFilter(
            source,
            includeOnly = true,
            packages = setOf("org.telegram.messenger", "com.discord"),
        )
        assertTrue("IncludedApplications = com.discord, org.telegram.messenger" in edited)
        assertEquals(1, Regex("IncludedApplications\\s*=").findAll(edited).count())
        assertEquals(0, Regex("ExcludedApplications\\s*=").findAll(edited).count())
        assertTrue("AllowedIPs = 0.0.0.0/0" in edited)
        assertTrue(edited.endsWith("\n"))
    }

    @Test
    fun excludeSelectedUsesOnlyExcludedDirective() {
        val edited = AwgInterfaceConfigEditor.replaceApplicationFilter(
            source,
            includeOnly = false,
            packages = setOf("com.example.app"),
        )
        assertTrue("ExcludedApplications = com.example.app" in edited)
        assertEquals(0, Regex("IncludedApplications\\s*=").findAll(edited).count())
    }

    @Test
    fun dnsReplacementTouchesOnlyInterfaceAndPreservesCrlf() {
        val crlf = source.replace("\n", "\r\n")
        val edited = AwgInterfaceConfigEditor.replaceDnsServers(crlf, listOf("1.1.1.1", "1.0.0.1"))
        assertTrue("DNS = 1.1.1.1, 1.0.0.1" in edited)
        assertEquals(1, Regex("(?im)^\\s*DNS\\s*=").findAll(edited).count())
        assertTrue("AllowedIPs = 0.0.0.0/0" in edited)
        assertTrue("\r\n" in edited)
    }

    @Test
    fun invalidPackagesAndDnsEndpointsAreRejected() {
        assertFailsWith<IllegalArgumentException> {
            AwgInterfaceConfigEditor.replaceApplicationFilter(source, true, setOf("not a package"))
        }
        assertFailsWith<IllegalArgumentException> {
            AwgInterfaceConfigEditor.replaceDnsServers(source, listOf("resolver.example"))
        }
        assertFailsWith<IllegalArgumentException> {
            AwgInterfaceConfigEditor.replaceDnsServers(source, listOf("999.1.1.1"))
        }
    }

    @Test
    fun missingInterfaceSectionIsRejected() {
        assertFailsWith<IllegalArgumentException> {
            AwgInterfaceConfigEditor.replaceDnsServers("[Peer]\nAllowedIPs = 0.0.0.0/0", listOf("1.1.1.1"))
        }
    }
}
