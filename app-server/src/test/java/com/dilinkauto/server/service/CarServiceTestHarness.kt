@file:Suppress("MatchingDeclarationName")

package com.dilinkauto.server.service

import android.content.SharedPreferences

/**
 * 供 `com.dilinkauto.server.service` 包内单测共享的轻量内存偏好与反射测试夹具。
 *
 * 集中收敛原本散落在 12 个服务单测中的 `InMemoryPrefs` 与 `sun.misc.Unsafe` / 字段反射辅助方法，
 * 不改动 `app-server/src/main/` 生产代码，也不暴露给包外。
 */
@Suppress("TooManyFunctions")
internal class InMemoryPrefs : SharedPreferences {
    private val store = mutableMapOf<String, Any?>()

    override fun getAll(): MutableMap<String, *> = store

    override fun getString(key: String?, defValue: String?): String? =
        (store[key] as? String) ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        (store[key] as? MutableSet<String>) ?: defValues

    override fun getInt(key: String?, defValue: Int): Int =
        (store[key] as? Int) ?: defValue

    override fun getLong(key: String?, defValue: Long): Long =
        (store[key] as? Long) ?: defValue

    override fun getFloat(key: String?, defValue: Float): Float =
        (store[key] as? Float) ?: defValue

    override fun getBoolean(key: String?, defValue: Boolean): Boolean =
        (store[key] as? Boolean) ?: defValue

    override fun contains(key: String?): Boolean = store.containsKey(key)

    override fun edit(): SharedPreferences.Editor = Editor()

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) {
        // 内存测试替身无需分发变更回调。
    }

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) {
        // 内存测试替身无需分发变更回调。
    }

    @Suppress("TooManyFunctions")
    private inner class Editor : SharedPreferences.Editor {
        private val pending = mutableMapOf<String, Any?>()
        private val removals = mutableSetOf<String>()
        private var clearRequested = false

        override fun putString(key: String?, value: String?): SharedPreferences.Editor =
            also {
                val nonNullKey = key!!
                removals.remove(nonNullKey)
                pending[nonNullKey] = value
            }

        override fun putStringSet(
            key: String?,
            values: MutableSet<String>?,
        ): SharedPreferences.Editor =
            also {
                val nonNullKey = key!!
                removals.remove(nonNullKey)
                pending[nonNullKey] = values
            }

        override fun putInt(key: String?, value: Int): SharedPreferences.Editor =
            also {
                val nonNullKey = key!!
                removals.remove(nonNullKey)
                pending[nonNullKey] = value
            }

        override fun putLong(key: String?, value: Long): SharedPreferences.Editor =
            also {
                val nonNullKey = key!!
                removals.remove(nonNullKey)
                pending[nonNullKey] = value
            }

        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor =
            also {
                val nonNullKey = key!!
                removals.remove(nonNullKey)
                pending[nonNullKey] = value
            }

        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor =
            also {
                val nonNullKey = key!!
                removals.remove(nonNullKey)
                pending[nonNullKey] = value
            }

        override fun remove(key: String?): SharedPreferences.Editor =
            also {
                val nonNullKey = key!!
                pending.remove(nonNullKey)
                removals.add(nonNullKey)
            }

        override fun clear(): SharedPreferences.Editor =
            also {
                pending.clear()
                removals.clear()
                clearRequested = true
            }

        override fun commit(): Boolean {
            flush()
            return true
        }

        override fun apply() = flush()

        private fun flush() {
            if (clearRequested) {
                store.clear()
            }
            removals.forEach { store.remove(it) }
            store.putAll(pending)
        }
    }
}

/** 经由 [CarPrefs] 既有 `internal` 构造函数构建纯 JVM 内存版偏好门面。 */
internal fun newInMemoryCarPrefs(prefs: SharedPreferences = InMemoryPrefs()): CarPrefs =
    CarPrefs(prefs)

/** 绕过 Android 构造链，在纯 JVM 单测中分配目标类实例。 */
@Suppress("UNCHECKED_CAST")
internal fun <T> allocateInstance(clazz: Class<T>): T {
    val unsafeClass = Class.forName("sun.misc.Unsafe")
    val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
    val unsafe = field.get(null)
    return unsafeClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, clazz) as T
}

/** 沿继承链查找并写入实例字段；整条继承链均不存在时抛出 [NoSuchFieldException]。 */
internal fun setField(obj: Any, name: String, value: Any?) {
    var cls: Class<*>? = obj.javaClass
    while (cls != null) {
        try {
            val field = cls.getDeclaredField(name)
            field.isAccessible = true
            field.set(obj, value)
            return
        } catch (_: NoSuchFieldException) {
            cls = cls.superclass
        }
    }
    throw NoSuchFieldException(name)
}

/** 沿继承链查找并读取实例字段；整条继承链均不存在时抛出 [NoSuchFieldException]。 */
internal fun getField(obj: Any, name: String): Any? {
    var cls: Class<*>? = obj.javaClass
    while (cls != null) {
        try {
            val field = cls.getDeclaredField(name)
            field.isAccessible = true
            return field.get(obj)
        } catch (_: NoSuchFieldException) {
            cls = cls.superclass
        }
    }
    throw NoSuchFieldException(name)
}
