package com.dilinkauto.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class DiscoveryTest {
    @Test
    fun exactServiceNameMatches() {
        assertTrue(Discovery.isCompatibleServiceName("DiLink-Auto"))
    }

    @Test
    fun conflictRenamedServiceMatches() {
        assertTrue(Discovery.isCompatibleServiceName("DiLink-Auto (1)"))
        assertTrue(Discovery.isCompatibleServiceName("DiLink-Auto (2)"))
        assertTrue(Discovery.isCompatibleServiceName("DiLink-Auto (12)"))
    }

    @Test
    fun foreignServiceNameRejected() {
        assertFalse(Discovery.isCompatibleServiceName("OtherDevice"))
        assertFalse(Discovery.isCompatibleServiceName("DiLink"))
        assertFalse(Discovery.isCompatibleServiceName("AppleTV"))
        assertFalse(Discovery.isCompatibleServiceName(null))
        assertFalse(Discovery.isCompatibleServiceName(""))
    }

    @Test
    fun selectHostAddressPrefersIpv4OverIpv6() {
        val ipv6 = InetAddress.getByName("fe80::1")
        val ipv4 = InetAddress.getByName("192.168.43.10")
        assertEquals("192.168.43.10", Discovery.selectHostAddress(listOf(ipv6, ipv4)))
    }

    @Test
    fun selectHostAddressFallsBackToFirstAddressWhenNoIpv4() {
        val ipv6First = InetAddress.getByName("2001:db8::1")
        val ipv6Second = InetAddress.getByName("2001:db8::2")
        assertEquals(ipv6First.hostAddress, Discovery.selectHostAddress(listOf(ipv6First, ipv6Second)))
    }

    @Test
    fun selectHostAddressReturnsNullWhenEmpty() {
        assertNull(Discovery.selectHostAddress(emptyList()))
    }

    @Test
    fun buildDiscoveredServiceValidatesPortAndExtractsDeviceName() {
        val attrs = mapOf("device" to "Pixel 8".toByteArray(Charsets.UTF_8))
        val service =
            Discovery.buildDiscoveredService(
                name = "DiLink-Auto",
                host = "192.168.43.10",
                port = Ports.DEFAULT_PORT,
                attributes = attrs,
            )
        assertEquals(
            Discovery.DiscoveredService(
                name = "DiLink-Auto",
                host = "192.168.43.10",
                port = Ports.DEFAULT_PORT,
                deviceName = "Pixel 8",
            ),
            service,
        )
    }

    @Test
    fun buildDiscoveredServiceDefaultsDeviceNameWhenMissing() {
        val service =
            Discovery.buildDiscoveredService(
                name = "DiLink-Auto",
                host = "192.168.43.10",
                port = 9637,
                attributes = emptyMap(),
            )
        assertEquals("Unknown", service?.deviceName)
    }

    @Test
    fun buildDiscoveredServiceRejectsInvalidPortsAndMissingHostOrName() {
        assertNull(Discovery.buildDiscoveredService("DiLink-Auto", "192.168.43.10", 0, null))
        assertNull(Discovery.buildDiscoveredService("DiLink-Auto", "192.168.43.10", -1, null))
        assertNull(Discovery.buildDiscoveredService("DiLink-Auto", "192.168.43.10", 65536, null))
        assertNull(Discovery.buildDiscoveredService("DiLink-Auto", null, 9637, null))
        assertNull(Discovery.buildDiscoveredService("DiLink-Auto", "", 9637, null))
        assertNull(Discovery.buildDiscoveredService(null, "192.168.43.10", 9637, null))
        assertNull(Discovery.buildDiscoveredService("", "192.168.43.10", 9637, null))
    }
}
