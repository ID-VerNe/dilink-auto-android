package com.dilinkauto.client.service

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.dilinkauto.client.BuildConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * 启动期 `UpdateManager.init` 异步恢复、预校验跳过哈希与并发保护单测（纯 JVM）。
 */
class UpdateManagerInitTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeContext(
        private val dir: File,
        private val prefs: SharedPreferences,
    ) : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = dir
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val map = ConcurrentHashMap<String, Any>()

        override fun getAll(): MutableMap<String, *> = HashMap(map)
        override fun getString(key: String, defValue: String?): String? = map[key] as? String ?: defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String): Boolean = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val updates = LinkedHashMap<String, Any?>()
            private var clearAll = false

            override fun putString(key: String, value: String?) = apply { updates[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?) = this
            override fun putInt(key: String, value: Int) = apply { updates[key] = value }
            override fun putLong(key: String, value: Long) = apply { updates[key] = value }
            override fun putFloat(key: String, value: Float) = apply { updates[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { updates[key] = value }
            override fun remove(key: String) = apply { updates[key] = null }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) map.clear()
                for ((k, v) in updates) {
                    if (v == null) map.remove(k) else map[k] = v
                }
            }
        }
    }

    private fun writeSizedApk(file: File, sizeBytes: Int, fillByte: Int = 0x5A): String {
        val chunk = ByteArray(64 * 1024) { fillByte.toByte() }
        FileOutputStream(file).use { out ->
            var remaining = sizeBytes
            while (remaining > 0) {
                val n = minOf(remaining, chunk.size)
                out.write(chunk, 0, n)
                remaining -= n
            }
        }
        return sha256Hex(file)
    }

    private fun writePendingMeta(prefs: SharedPreferences, version: String, size: Long, sha256: String) {
        prefs.edit()
            .putString("update_pending_version", version)
            .putLong("update_pending_size", size)
            .putString("update_pending_sha256", sha256)
            .apply()
    }

    @Test
    fun `init restores valid pending apk asynchronously and cleans temp file`() = runBlocking {
        val filesDir = tempFolder.newFolder("valid")
        val prefs = InMemorySharedPreferences()
        val context = FakeContext(filesDir, prefs)
        val apk = File(filesDir, "update.apk")
        val tmp = File(filesDir, "update.apk.tmp")
        val size = 2 * 1024 * 1024
        val sha = writeSizedApk(apk, size)
        tmp.writeBytes(byteArrayOf(1, 2, 3))
        writePendingMeta(prefs, "20991231-2359", size.toLong(), sha)

        UpdateManager.init(context)
        UpdateManager.awaitStartupRestore()

        assertEquals(UpdateState.ReadyToInstall("20991231-2359"), UpdateManager.updateState.value)
        assertFalse("update.apk.tmp 应被异步清理", tmp.exists())
        assertTrue("合法待安装 update.apk 应保留", apk.exists())
    }

    @Test
    fun `init discards already installed obsolete apk and clears metadata`() = runBlocking {
        val filesDir = tempFolder.newFolder("obsolete")
        val prefs = InMemorySharedPreferences()
        val context = FakeContext(filesDir, prefs)
        val apk = File(filesDir, "update.apk")
        val size = 1024 * 1024
        val sha = writeSizedApk(apk, size)
        writePendingMeta(prefs, BuildConfig.VERSION_NAME, size.toLong(), sha)

        UpdateManager.init(context)
        UpdateManager.awaitStartupRestore()

        assertEquals(UpdateState.Idle, UpdateManager.updateState.value)
        assertFalse("已安装的残留 update.apk 应被删除", apk.exists())
        assertFalse("已安装的待安装元数据应被清理", prefs.contains("update_pending_version"))
    }

    @Test
    fun `repeated init cancels prior restore and keeps latest state`() = runBlocking {
        val firstDir = tempFolder.newFolder("first")
        val firstPrefs = InMemorySharedPreferences()
        val firstApk = File(firstDir, "update.apk")
        val size = 4 * 1024 * 1024
        val sha = writeSizedApk(firstApk, size)
        writePendingMeta(firstPrefs, "20991231-2359", size.toLong(), sha)

        val secondDir = tempFolder.newFolder("second")
        val secondPrefs = InMemorySharedPreferences()

        UpdateManager.init(FakeContext(firstDir, firstPrefs))
        UpdateManager.init(FakeContext(secondDir, secondPrefs))
        UpdateManager.awaitStartupRestore()

        assertEquals(UpdateState.Idle, UpdateManager.updateState.value)
    }

    @Test
    fun `checkForUpdate awaits startup restore and does not overwrite ReadyToInstall`() = runBlocking {
        val filesDir = tempFolder.newFolder("race")
        val prefs = InMemorySharedPreferences()
        val context = FakeContext(filesDir, prefs)
        val apk = File(filesDir, "update.apk")
        val size = 2 * 1024 * 1024
        val sha = writeSizedApk(apk, size)
        writePendingMeta(prefs, "20991231-2359", size.toLong(), sha)

        UpdateManager.init(context)
        UpdateManager.checkForUpdate(force = true)
        UpdateManager.awaitStartupRestore()

        assertEquals(UpdateState.ReadyToInstall("20991231-2359"), UpdateManager.updateState.value)
    }

    @Test
    fun `dismissAvailableVersion persists across init and clears on manual check`() = runBlocking {
        val filesDir = tempFolder.newFolder("dismiss-persist")
        val prefs = InMemorySharedPreferences()
        val context = FakeContext(filesDir, prefs)

        UpdateManager.init(context)
        UpdateManager.awaitStartupRestore()
        UpdateManager.dismissAvailableVersion("1.4.2")
        assertEquals("1.4.2", UpdateManager.dismissedVersion.value)

        // Simulate cold restart with same SharedPreferences.
        UpdateManager.init(context)
        UpdateManager.awaitStartupRestore()
        assertEquals("1.4.2", UpdateManager.dismissedVersion.value)

        // Manual check from Settings clears dismissed version without hitting the network.
        val stubManifest = UpdateManifest(
            version = BuildConfig.VERSION_NAME,
            tag = "v${BuildConfig.VERSION_NAME}",
            htmlUrl = "",
            notes = "",
            phoneApk = UpdateAsset(name = "phone.apk", size = 0L, sha256 = "", url = ""),
        )
        UpdateManager.manifestFetcherForTest = { stubManifest }
        try {
            UpdateManager.checkForUpdate(force = true)
            UpdateManager.awaitCheck()
            assertEquals(null, UpdateManager.dismissedVersion.value)
        } finally {
            UpdateManager.manifestFetcherForTest = null
        }
    }
}
