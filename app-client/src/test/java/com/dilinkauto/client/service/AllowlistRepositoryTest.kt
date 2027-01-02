package com.dilinkauto.client.service

import android.content.ContextWrapper
import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AllowlistRepositoryTest {

    private class FakePrefs : SharedPreferences {
        val map = mutableMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = map
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = FakeEditor(this)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        class FakeEditor(private val prefs: FakePrefs) : SharedPreferences.Editor {
            private val temp = mutableMapOf<String, Any?>()
            private var clear = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                temp[key!!] = value
                return this
            }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor {
                temp[key!!] = values?.toSet()
                return this
            }
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor {
                temp[key!!] = value
                return this
            }
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor {
                temp[key!!] = value
                return this
            }
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor {
                temp[key!!] = value
                return this
            }
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor {
                temp[key!!] = value
                return this
            }
            override fun remove(key: String?): SharedPreferences.Editor {
                temp[key!!] = null
                return this
            }
            override fun clear(): SharedPreferences.Editor {
                clear = true
                return this
            }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clear) prefs.map.clear()
                temp.forEach { (k, v) ->
                    if (v == null) prefs.map.remove(k) else prefs.map[k] = v
                }
            }
        }
    }

    private class FakeCtx : ContextWrapper(null)

    @Test
    fun `unconfigured repository returns null allowed packages`() {
        val prefs = FakePrefs()
        val repo = AllowlistRepository(
            context = FakeCtx(),
            prefs = prefs,
            isServiceRunning = { false },
        )

        assertFalse(repo.isConfigured())
        assertNull(repo.getAllowedPackages())
    }

    @Test
    fun `saveAllowedPackages stores packages and marks configured`() {
        val prefs = FakePrefs()
        var notified = false
        val repo = AllowlistRepository(
            context = FakeCtx(),
            prefs = prefs,
            isServiceRunning = {
                notified = true
                false
            },
        )

        repo.saveAllowedPackages(setOf("com.example.app1", "com.example.app2"), notifyService = true)

        assertTrue(repo.isConfigured())
        assertEquals(setOf("com.example.app1", "com.example.app2"), repo.getAllowedPackages())
        assertTrue(notified)
    }

    @Test
    fun `saveAllowedPackages respects notifyService false`() {
        val prefs = FakePrefs()
        var notified = false
        val repo = AllowlistRepository(
            context = FakeCtx(),
            prefs = prefs,
            isServiceRunning = {
                notified = true
                false
            },
        )

        repo.saveAllowedPackages(setOf("com.example.app"), notifyService = false)

        assertTrue(repo.isConfigured())
        assertFalse(notified)
    }

    @Test
    fun `legacy unordered StringSet migrates once to deterministic ordered list`() {
        val prefs = FakePrefs()
        prefs.map[AllowlistRepository.KEY_PACKAGES] = setOf("com.z.app", "com.a.app", "com.m.app")
        prefs.map[AllowlistRepository.KEY_CONFIGURED] = true
        val repo = AllowlistRepository(
            context = FakeCtx(),
            prefs = prefs,
            isServiceRunning = { false },
        )

        val migrated = repo.getOrderedAllowedPackages()
        assertEquals(listOf("com.a.app", "com.m.app", "com.z.app"), migrated)
        assertTrue(prefs.contains(AllowlistRepository.KEY_ORDERED_PACKAGES))
    }

    @Test
    fun `saveOrderedAllowedPackages preserves custom order and clears removed startup package`() {
        val prefs = FakePrefs()
        val repo = AllowlistRepository(
            context = FakeCtx(),
            prefs = prefs,
            isServiceRunning = { false },
        )

        repo.saveOrderedAllowedPackages(
            listOf("com.music.app", "com.nav.app", "com.chat.app"),
            notifyService = false,
        )
        repo.saveDefaultStartupPackage("com.nav.app", notifyService = false)

        assertEquals(listOf("com.music.app", "com.nav.app", "com.chat.app"), repo.getOrderedAllowedPackages())
        assertEquals("com.nav.app", repo.getDefaultStartupPackage())

        // Removing the startup package from allowed list automatically clears it
        repo.saveOrderedAllowedPackages(listOf("com.music.app", "com.chat.app"), notifyService = false)
        assertEquals(listOf("com.music.app", "com.chat.app"), repo.getOrderedAllowedPackages())
        assertNull(repo.getDefaultStartupPackage())
    }

    @Test
    fun `saveDefaultStartupPackage rejects invalid package names and supports clearing`() {
        val prefs = FakePrefs()
        val repo = AllowlistRepository(
            context = FakeCtx(),
            prefs = prefs,
            isServiceRunning = { false },
        )
        repo.saveOrderedAllowedPackages(listOf("com.nav.app"), notifyService = false)
        repo.saveDefaultStartupPackage("com.bad;rm -rf /", notifyService = false)
        assertNull(repo.getDefaultStartupPackage())

        repo.saveDefaultStartupPackage("com.nav.app", notifyService = false)
        assertEquals("com.nav.app", repo.getDefaultStartupPackage())

        repo.saveDefaultStartupPackage(null, notifyService = false)
        assertNull(repo.getDefaultStartupPackage())
    }

    @Test
    fun `AppInfoProvider sortAppInfos respects phone custom order with category fallback`() {
        val apps = listOf(
            com.dilinkauto.protocol.AppInfo("com.a.nav", "Nav", com.dilinkauto.protocol.AppCategory.NAVIGATION),
            com.dilinkauto.protocol.AppInfo("com.b.music", "Music", com.dilinkauto.protocol.AppCategory.MUSIC),
            com.dilinkauto.protocol.AppInfo("com.c.chat", "Chat", com.dilinkauto.protocol.AppCategory.COMMUNICATION),
        )
        val ordered = AppInfoProvider.sortAppInfos(apps, listOf("com.c.chat", "com.b.music", "com.a.nav"))
        assertEquals(listOf("com.c.chat", "com.b.music", "com.a.nav"), ordered.map { it.packageName })

        val fallback = AppInfoProvider.sortAppInfos(apps, null)
        assertEquals(listOf("com.a.nav", "com.b.music", "com.c.chat"), fallback.map { it.packageName })
    }
}
