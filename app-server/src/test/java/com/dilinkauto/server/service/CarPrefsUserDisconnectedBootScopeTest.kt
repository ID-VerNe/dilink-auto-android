package com.dilinkauto.server.service

import android.content.SharedPreferences
import com.dilinkauto.protocol.AppPrefs
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `CarPrefs.userDisconnected` 启动周期作用域单测。
 *
 * 验证：
 *  1. 同一 `BOOT_COUNT` 内（含重启 App / 重新构造 `CarPrefs`）保持 `true`；
 *  2. 车机重启、`BOOT_COUNT` 递增后自动回落为 `false`，下次行程恢复自动重连；
 *  3. 显式清零后移除启动计数记录；
 *  4. 无法读取 `BOOT_COUNT`（或旧版遗留无 bootCount 的标志）时安全回退到原始布尔值。
 */
class CarPrefsUserDisconnectedBootScopeTest {

    private class InMemoryPrefs : SharedPreferences {
        private val store = mutableMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = store
        override fun getString(key: String?, defValue: String?): String? = (store[key] as? String) ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (store[key] as? MutableSet<String>) ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = (store[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (store[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (store[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (store[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = store.containsKey(key)
        override fun edit(): SharedPreferences.Editor = Editor()
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        private inner class Editor : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private val removals = mutableSetOf<String>()

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = also { pending[key!!] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = also { pending[key!!] = values }
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = also { pending[key!!] = value }
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = also { pending[key!!] = value }
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = also { pending[key!!] = value }
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = also { pending[key!!] = value }
            override fun remove(key: String?): SharedPreferences.Editor = also { removals.add(key!!) }
            override fun clear(): SharedPreferences.Editor = also { removals.addAll(store.keys) }
            override fun commit(): Boolean { flush(); return true }
            override fun apply() = flush()

            private fun flush() {
                removals.forEach { store.remove(it) }
                store.putAll(pending)
            }
        }
    }

    @Test
    fun `userDisconnected stays true within the same boot count`() {
        val backing = InMemoryPrefs()
        var currentBoot = 7
        val carPrefs = CarPrefs(backing) { currentBoot }

        assertFalse("初始默认应为 false", carPrefs.userDisconnected)

        carPrefs.userDisconnected = true
        assertTrue("同一启动周期内应保持 true", carPrefs.userDisconnected)

        // 模拟进程重启后新建 CarPrefs 实例，但车机未重启（BOOT_COUNT 不变）
        val restartedPrefs = CarPrefs(backing) { currentBoot }
        assertTrue("同一次开机周期内重启应用后仍应保持 true", restartedPrefs.userDisconnected)
    }

    @Test
    fun `userDisconnected resets to false when boot count increments`() {
        val backing = InMemoryPrefs()
        var currentBoot = 7
        val carPrefs = CarPrefs(backing) { currentBoot }

        carPrefs.userDisconnected = true
        assertTrue(carPrefs.userDisconnected)

        // 模拟车机重启进入下一次行程
        currentBoot = 8
        assertFalse("车机重启（BOOT_COUNT 递增）后应返回 false 以便自动重连", carPrefs.userDisconnected)

        // 新行程里用户再次手动断开，应绑定到新的 boot count
        carPrefs.userDisconnected = true
        assertTrue("新启动周期重新断开后应返回 true", carPrefs.userDisconnected)
    }

    @Test
    fun `clearing userDisconnected removes stored boot count`() {
        val backing = InMemoryPrefs()
        val carPrefs = CarPrefs(backing) { 12 }

        carPrefs.userDisconnected = true
        assertTrue(backing.contains(CarPrefs.USER_DISCONNECTED_BOOT_COUNT))

        carPrefs.userDisconnected = false
        assertFalse(carPrefs.userDisconnected)
        assertFalse("清零后应同步移除 boot count 记录", backing.contains(CarPrefs.USER_DISCONNECTED_BOOT_COUNT))
    }

    @Test
    fun `falls back to raw boolean when boot count is unavailable`() {
        val backing = InMemoryPrefs()
        val carPrefsNoBoot = CarPrefs(backing) { null }

        carPrefsNoBoot.userDisconnected = true
        assertTrue("无法读取 BOOT_COUNT 时应回退到原始布尔值 true", carPrefsNoBoot.userDisconnected)

        carPrefsNoBoot.userDisconnected = false
        assertFalse("清零后应返回 false", carPrefsNoBoot.userDisconnected)
    }

    @Test
    fun `falls back to raw boolean when provider is null or legacy pref has no boot count`() {
        val backing = InMemoryPrefs()
        backing.edit().putBoolean(AppPrefs.USER_DISCONNECTED, true).apply()

        val legacyWithBoot = CarPrefs(backing) { 42 }
        assertTrue("旧版遗留布尔值（无 boot count）应安全回退为 true", legacyWithBoot.userDisconnected)

        val nullProvider = CarPrefs(backing, bootCountProvider = null)
        assertTrue("bootCountProvider 为 null 时应安全回退为 true", nullProvider.userDisconnected)
    }
}
