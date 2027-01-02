package com.dilinkauto.server.data

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.dilinkauto.protocol.Ports
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 验证 [ManualConnectState.parseEndpoint] 的地址与端口校验规则、存储格式化及
 * [ManualConnectState.defaultIp] 对已存储脏值的忽略逻辑。
 */
class ManualConnectStateTest {

    @Test
    fun parseEndpoint_acceptsValidIpv4WithAndWithoutPort() {
        assertEquals(
            ManualEndpointResult.Valid(ManualEndpoint("192.168.43.1", Ports.DEFAULT_PORT)),
            ManualConnectState.parseEndpoint("192.168.43.1"),
        )
        assertEquals(
            ManualEndpointResult.Valid(ManualEndpoint("192.168.43.1", 19876)),
            ManualConnectState.parseEndpoint("  192.168.43.1:19876  "),
        )
        assertEquals(
            ManualEndpointResult.Valid(ManualEndpoint("10.0.0.1", 1)),
            ManualConnectState.parseEndpoint("10.0.0.1:1"),
        )
        assertEquals(
            ManualEndpointResult.Valid(ManualEndpoint("255.255.255.255", 65535)),
            ManualConnectState.parseEndpoint("255.255.255.255:65535"),
        )
    }

    @Test
    fun parseEndpoint_acceptsBracketedIpv6WithAndWithoutPort() {
        assertEquals(
            ManualEndpointResult.Valid(ManualEndpoint("fe80::1", Ports.DEFAULT_PORT)),
            ManualConnectState.parseEndpoint("[fe80::1]"),
        )
        assertEquals(
            ManualEndpointResult.Valid(ManualEndpoint("::1", 28765)),
            ManualConnectState.parseEndpoint("[::1]:28765"),
        )
    }

    @Test
    fun parseEndpoint_acceptsValidLanHostnames() {
        assertEquals(
            ManualEndpointResult.Valid(ManualEndpoint("phone.local", Ports.DEFAULT_PORT)),
            ManualConnectState.parseEndpoint("phone.local"),
        )
        assertEquals(
            ManualEndpointResult.Valid(ManualEndpoint("my-phone-01", 9000)),
            ManualConnectState.parseEndpoint("my-phone-01:9000"),
        )
    }

    @Test
    fun parseEndpoint_rejectsBlankInput() {
        assertEquals(
            ManualEndpointResult.Error(ManualEndpointError.BLANK),
            ManualConnectState.parseEndpoint(""),
        )
        assertEquals(
            ManualEndpointResult.Error(ManualEndpointError.BLANK),
            ManualConnectState.parseEndpoint("   \t  "),
        )
    }

    @Test
    fun parseEndpoint_rejectsInvalidHosts() {
        val invalidHosts = listOf(
            "192.168.43.999",
            "192.168.43",
            "192.168.01.1",
            "192.168.43.1 extra",
            "http://192.168.43.1",
            "-badhost",
            "badhost-",
            "bad..host",
            "[fe80::1",
            "[notipv6]",
            "[fe80::1]extra",
            "fe80::1",
        )
        for (raw in invalidHosts) {
            assertEquals(
                "期望 $raw 判定为 INVALID_HOST",
                ManualEndpointResult.Error(ManualEndpointError.INVALID_HOST),
                ManualConnectState.parseEndpoint(raw),
            )
        }
    }

    @Test
    fun parseEndpoint_rejectsInvalidPorts() {
        val invalidPorts = listOf(
            "192.168.43.1:0",
            "192.168.43.1:65536",
            "192.168.43.1:-1",
            "192.168.43.1:abc",
            "192.168.43.1:",
            "[::1]:0",
            "[::1]:70000",
        )
        for (raw in invalidPorts) {
            assertEquals(
                "期望 $raw 判定为 INVALID_PORT",
                ManualEndpointResult.Error(ManualEndpointError.INVALID_PORT),
                ManualConnectState.parseEndpoint(raw),
            )
        }
    }

    @Test
    fun toStorageString_omitsDefaultPortAndPreservesCustomPortAndIpv6Brackets() {
        assertEquals(
            "192.168.43.1",
            ManualEndpoint("192.168.43.1", Ports.DEFAULT_PORT).toStorageString(),
        )
        assertEquals(
            "192.168.43.1:19876",
            ManualEndpoint("192.168.43.1", 19876).toStorageString(),
        )
        assertEquals(
            "[fe80::1]",
            ManualEndpoint("fe80::1", Ports.DEFAULT_PORT).toStorageString(),
        )
        assertEquals(
            "[fe80::1]:28765",
            ManualEndpoint("fe80::1", 28765).toStorageString(),
        )
    }

    @Test
    fun defaultIp_ignoresInvalidStoredValueAndFallsBackToHotspotDefault() {
        val prefs = StubSharedPreferences(mutableMapOf("last_manual_ip" to "192.168.43.999"))
        val state = ManualConnectState(FakePrefsContext(prefs))
        assertEquals("192.168.43.1", state.defaultIp)
    }

    @Test
    fun defaultIp_returnsNormalizedValidStoredEndpoint() {
        val prefs = StubSharedPreferences(mutableMapOf("last_manual_ip" to " 192.168.10.2:19876 "))
        val state = ManualConnectState(FakePrefsContext(prefs))
        assertEquals("192.168.10.2:19876", state.defaultIp)
    }

    private class FakePrefsContext(
        private val prefs: SharedPreferences,
    ) : ContextWrapper(null) {
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
        override fun getApplicationContext(): Context = this
        override fun getSystemService(name: String): Any? = null
    }

    @Suppress("TooManyFunctions")
    private class StubSharedPreferences(
        private val store: MutableMap<String, Any?> = mutableMapOf(),
    ) : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = store
        override fun getString(key: String?, defValue: String?): String? =
            (store[key] as? String) ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = (store[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (store[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (store[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (store[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = store.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val staged = mutableMapOf<String, Any?>()
            override fun putString(key: String?, value: String?): SharedPreferences.Editor =
                also { if (key != null) staged[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = this
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = this
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = this
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = this
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = this
            override fun remove(key: String?): SharedPreferences.Editor =
                also { if (key != null) staged.remove(key) }
            override fun clear(): SharedPreferences.Editor = also { staged.clear() }
            override fun commit(): Boolean {
                store.putAll(staged)
                return true
            }
            override fun apply() {
                store.putAll(staged)
            }
        }
        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit
    }
}
