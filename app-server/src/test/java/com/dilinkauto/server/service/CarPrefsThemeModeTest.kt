package com.dilinkauto.server.service

import android.content.SharedPreferences
import com.dilinkauto.protocol.AppPrefs
import com.dilinkauto.server.ui.theme.CarThemeMode
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [CarPrefs.themeMode] 与 [CarPrefs.themeModeFlow] 的持久化及脏值归一化测试。
 */
class CarPrefsThemeModeTest {

    @Test
    fun defaultThemeMode_isAuto() {
        val prefs = CarPrefs(InMemorySharedPreferences())
        assertEquals(CarThemeMode.AUTO, prefs.themeMode)
        assertEquals(CarThemeMode.AUTO, prefs.themeModeFlow.value)
    }

    @Test
    fun setThemeMode_updatesFlowAndPersistsAcrossRestart() {
        val backing = InMemorySharedPreferences()
        val firstSession = CarPrefs(backing)

        firstSession.themeMode = CarThemeMode.LIGHT
        assertEquals(CarThemeMode.LIGHT, firstSession.themeMode)
        assertEquals(CarThemeMode.LIGHT, firstSession.themeModeFlow.value)
        assertEquals("LIGHT", backing.getString(AppPrefs.THEME_MODE, null))

        // 模拟进程重启后重新构造 CarPrefs
        val secondSession = CarPrefs(backing)
        assertEquals(CarThemeMode.LIGHT, secondSession.themeMode)
        assertEquals(CarThemeMode.LIGHT, secondSession.themeModeFlow.value)

        secondSession.themeMode = CarThemeMode.DARK
        assertEquals(CarThemeMode.DARK, secondSession.themeModeFlow.value)

        val thirdSession = CarPrefs(backing)
        assertEquals(CarThemeMode.DARK, thirdSession.themeMode)
        assertEquals(CarThemeMode.DARK, thirdSession.themeModeFlow.value)
    }

    @Test
    fun invalidStoredValue_normalizesToAutoOnInitAndRead() {
        val backing = InMemorySharedPreferences(
            mutableMapOf(AppPrefs.THEME_MODE to "CORRUPTED_VALUE"),
        )
        val prefs = CarPrefs(backing)
        assertEquals(CarThemeMode.AUTO, prefs.themeModeFlow.value)
        assertEquals(CarThemeMode.AUTO, prefs.themeMode)
    }

    @Test
    fun nonStringStoredValue_normalizesToAutoWithoutCrashing() {
        val backing = InMemorySharedPreferences(
            mutableMapOf(AppPrefs.THEME_MODE to 999),
        )
        val prefs = CarPrefs(backing)
        assertEquals(CarThemeMode.AUTO, prefs.themeModeFlow.value)
        assertEquals(CarThemeMode.AUTO, prefs.themeMode)
    }

    @Test
    fun lowercaseStoredValue_normalizesToMatchingEnum() {
        val backing = InMemorySharedPreferences(
            mutableMapOf(AppPrefs.THEME_MODE to "  light  "),
        )
        val prefs = CarPrefs(backing)
        assertEquals(CarThemeMode.LIGHT, prefs.themeModeFlow.value)
        assertEquals(CarThemeMode.LIGHT, prefs.themeMode)
    }

    /** 最小内存版 SharedPreferences，用于纯 JVM 验证 CarPrefs 读写与类型异常兜底。 */
    private class InMemorySharedPreferences(
        private val data: MutableMap<String, Any?> = mutableMapOf(),
    ) : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = data.toMutableMap()

        override fun getString(key: String?, defValue: String?): String? {
            val v = data[key] ?: return defValue
            if (v !is String) throw ClassCastException("Expected String for $key, got ${v::class.java}")
            return v
        }

        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues

        override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue

        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue

        override fun contains(key: String?): Boolean = data.containsKey(key)

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private val removed = mutableSetOf<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = values
            }

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }

            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) removed.add(key)
            }

            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) data.clear()
                removed.forEach { data.remove(it) }
                data.putAll(pending)
            }
        }

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }
}
