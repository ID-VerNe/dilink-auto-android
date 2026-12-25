package com.dilinkauto.client

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * 屏幕级有界 LRU 图标缓存，将图标查询与光栅化从主线程卸载到 [ioDispatcher]。
 *
 * - 命中时直接返回内存中的缓存实例（或缺失哨兵），避免重复触发 `PackageManager` IPC 与软件绘制。
 * - 淘汰或清空时**不调用** `Bitmap.recycle()`，因为 `IconRenderer.toBitmap(..., rescale = false)`
 *   可能直接返回 `BitmapDrawable` 持有的位图。
 */
class AllowlistIconCache<T : Any>(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    /** 同步内存查询结果：区分「尚未加载」、「已确认缺失」与「已缓存」。 */
    sealed interface LookupResult<out T> {
        object NotLoaded : LookupResult<Nothing>
        object Missing : LookupResult<Nothing>
        data class Present<T : Any>(val value: T) : LookupResult<T>
    }

    private sealed interface CacheEntry<out T> {
        object Missing : CacheEntry<Nothing>
        data class Present<T : Any>(val value: T) : CacheEntry<T>
    }

    private val lock = Any()

    // 使用纯 JVM LinkedHashMap（accessOrder = true）实现有界 LRU，
    // 确保 Android 运行时与 JVM 单测行为完全一致。
    private val entries = object : LinkedHashMap<String, CacheEntry<T>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry<T>>?): Boolean {
            return size > maxEntries
        }
    }

    init {
        require(maxEntries > 0) { "maxEntries must be positive, was $maxEntries" }
    }

    /** 同步查询内存缓存，命中时刷新 LRU 访问顺序。 */
    fun lookup(key: String): LookupResult<T> = synchronized(lock) {
        when (val entry = entries[key]) {
            null -> LookupResult.NotLoaded
            CacheEntry.Missing -> LookupResult.Missing
            is CacheEntry.Present -> LookupResult.Present(entry.value)
        }
    }

    /** 同步获取已缓存的图标值；未加载或已确认缺失时均返回 null。 */
    fun getIfPresent(key: String): T? = when (val result = lookup(key)) {
        is LookupResult.Present -> result.value
        LookupResult.NotLoaded, LookupResult.Missing -> null
    }

    /**
     * 先查内存缓存；未命中时切到 [ioDispatcher] 执行 [loader] 并缓存结果（含缺失哨兵）。
     *
     * 在进入 [ioDispatcher] 前后均检查协程取消状态，快速滑动时离屏行可直接放弃加载，
     * 且取消不会写入缺失哨兵。
     */
    suspend fun getOrLoad(key: String, loader: () -> T?): T? {
        when (val cached = lookup(key)) {
            is LookupResult.Present -> return cached.value
            LookupResult.Missing -> return null
            LookupResult.NotLoaded -> Unit
        }

        currentCoroutineContext().ensureActive()

        return withContext(ioDispatcher) {
            currentCoroutineContext().ensureActive()

            // 切线程后再次检查缓存，避免并发重复加载。
            when (val cached = lookup(key)) {
                is LookupResult.Present -> return@withContext cached.value
                LookupResult.Missing -> return@withContext null
                LookupResult.NotLoaded -> Unit
            }

            val loaded = loader()
            val entry = if (loaded != null) CacheEntry.Present(loaded) else CacheEntry.Missing
            synchronized(lock) {
                entries[key] = entry
            }
            loaded
        }
    }

    /** 当前缓存条目数（含缺失哨兵）。 */
    fun size(): Int = synchronized(lock) { entries.size }

    /** 清空缓存（不回收任何 Bitmap）。 */
    fun clear() = synchronized(lock) { entries.clear() }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 128
    }
}
