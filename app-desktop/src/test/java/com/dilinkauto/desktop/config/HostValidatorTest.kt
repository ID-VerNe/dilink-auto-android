package com.dilinkauto.desktop.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [HostValidator] 单元测试：合法 IPv4 / 主机名与各类非法输入。 */
class HostValidatorTest {

    @Test
    fun validIpv4Addresses_passAndTrim() {
        assertEquals(HostValidation.Valid("192.168.43.1"), HostValidator.validate("192.168.43.1"))
        assertEquals(HostValidation.Valid("10.0.0.1"), HostValidator.validate("  10.0.0.1  "))
        assertEquals(HostValidation.Valid("127.0.0.1"), HostValidator.validate("127.0.0.1"))
        assertEquals(HostValidation.Valid("255.255.255.0"), HostValidator.validate("255.255.255.0"))
    }

    @Test
    fun validHostnames_pass() {
        assertEquals(HostValidation.Valid("localhost"), HostValidator.validate("localhost"))
        assertEquals(HostValidation.Valid("pixel-8.local"), HostValidator.validate("pixel-8.local"))
        assertEquals(HostValidation.Valid("phone1"), HostValidator.validate("phone1"))
    }

    @Test
    fun invalidIpv4Addresses_rejected() {
        assertTrue(HostValidator.validate("192.168.1.999") is HostValidation.Invalid)
        assertTrue(HostValidator.validate("192.168.1") is HostValidation.Invalid)
        assertTrue(HostValidator.validate("192.168.01.1") is HostValidation.Invalid)
        assertTrue(HostValidator.validate("192.168.1.1.1") is HostValidation.Invalid)
        assertTrue(HostValidator.validate("192.168..1") is HostValidation.Invalid)
    }

    @Test
    fun blankSchemesPortsAndSpaces_rejected() {
        assertTrue(HostValidator.validate("") is HostValidation.Invalid)
        assertTrue(HostValidator.validate("   ") is HostValidation.Invalid)
        assertTrue(HostValidator.validate("192.168.43.1:9637") is HostValidation.Invalid)
        assertTrue(HostValidator.validate("http://192.168.43.1") is HostValidation.Invalid)
        assertTrue(HostValidator.validate("192.168.43.1 /foo") is HostValidation.Invalid)
        assertTrue(HostValidator.validate("-bad-host") is HostValidation.Invalid)
    }
}
