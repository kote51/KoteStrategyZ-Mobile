package com.kotestrategyz.core

import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MtProtoIpv6AddressPolicyTest {
    private fun address(value: String) = InetAddress.getByName(value)

    @Test
    fun globalUnicastAddressIsAccepted() {
        assertTrue(MtProtoIpv6AddressPolicy.isGlobalUnicast(address("2001:4860:4860::8888")))
    }

    @Test
    fun uniqueLocalAddressIsRejected() {
        assertFalse(MtProtoIpv6AddressPolicy.isGlobalUnicast(address("fd12:3456:789a::1")))
    }

    @Test
    fun linkLocalAddressIsRejected() {
        assertFalse(MtProtoIpv6AddressPolicy.isGlobalUnicast(address("fe80::1")))
    }

    @Test
    fun multicastAddressIsRejected() {
        assertFalse(MtProtoIpv6AddressPolicy.isGlobalUnicast(address("ff02::1")))
    }

    @Test
    fun loopbackAndUnspecifiedAddressesAreRejected() {
        assertFalse(MtProtoIpv6AddressPolicy.isGlobalUnicast(address("::1")))
        assertFalse(MtProtoIpv6AddressPolicy.isGlobalUnicast(address("::")))
    }

    @Test
    fun ipv4AddressIsNeverAnIpv6Candidate() {
        assertFalse(MtProtoIpv6AddressPolicy.isGlobalUnicast(address("1.1.1.1")))
    }
    
    @Test
    fun documentationAndBenchmarkRangesAreRejected() {
        assertFalse(MtProtoIpv6AddressPolicy.isGlobalUnicast(address("2001:db8::1")))
        assertFalse(MtProtoIpv6AddressPolicy.isGlobalUnicast(address("3fff::1")))
        assertFalse(MtProtoIpv6AddressPolicy.isGlobalUnicast(address("2001:2::1")))
    }

    @Test
    fun specialPurposeAndTransitionRangesAreRejected() {
        assertFalse(MtProtoIpv6AddressPolicy.isGlobalUnicast(address("2001::1")))
        assertFalse(MtProtoIpv6AddressPolicy.isGlobalUnicast(address("2001:10::1")))
        assertFalse(MtProtoIpv6AddressPolicy.isGlobalUnicast(address("2002:c000:0201::1")))
        assertFalse(MtProtoIpv6AddressPolicy.isGlobalUnicast(address("5f00::1")))
    }
}
