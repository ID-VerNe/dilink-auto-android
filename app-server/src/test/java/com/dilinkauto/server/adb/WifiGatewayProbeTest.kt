package com.dilinkauto.server

import android.content.Context
import android.content.ContextWrapper
import com.dilinkauto.server.adb.WifiGatewayProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

/**
 * WifiGatewayProbe 单测：WiFi 网关查找的"取不到就返回 null"契约与默认 IPv4 路由判定。
 * ContextWrapper(null) 下 getSystemService 链路 NPE → 被 catch 吞掉 → null。
 */
class WifiGatewayProbeTest {
    @Test
    fun `returnsFallbackWhenServiceUnavailable`() {
        val ctx = ContextWrapper(null)
        assertNull("网关不可用必须返回 null", WifiGatewayProbe.gatewayIp(ctx))
        assertTrue("网关不可用必须回落 fallback", WifiGatewayProbe.gatewayIpOr(ctx) == "")
        assertEquals("1.2.3.4", WifiGatewayProbe.gatewayIpOr(ctx, "1.2.3.4"))
    }

    @Test
    fun `returnsFallbackWhenConnectivityServiceReturnsNull`() {
        val ctx = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = this
            override fun getSystemService(name: String): Any? = null
        }
        assertNull(WifiGatewayProbe.gatewayIp(ctx))
        assertEquals("192.168.43.1", WifiGatewayProbe.gatewayIpOr(ctx, "192.168.43.1"))
    }

    @Test
    fun `isDefaultIpv4GatewayAcceptsDefaultIpv4AndRejectsOthers`() {
        val ipv4 = InetAddress.getByName("192.168.43.1")
        val anyIpv4 = InetAddress.getByName("0.0.0.0")
        val ipv6 = InetAddress.getByName("fe80::1")

        assertTrue(WifiGatewayProbe.isDefaultIpv4Gateway(isDefaultRoute = true, gateway = ipv4))
        assertFalse(WifiGatewayProbe.isDefaultIpv4Gateway(isDefaultRoute = false, gateway = ipv4))
        assertFalse(WifiGatewayProbe.isDefaultIpv4Gateway(isDefaultRoute = true, gateway = anyIpv4))
        assertFalse(WifiGatewayProbe.isDefaultIpv4Gateway(isDefaultRoute = true, gateway = ipv6))
        assertFalse(WifiGatewayProbe.isDefaultIpv4Gateway(isDefaultRoute = true, gateway = null))
    }
}
