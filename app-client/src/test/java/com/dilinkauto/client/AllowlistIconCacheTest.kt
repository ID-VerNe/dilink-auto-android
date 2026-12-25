package com.dilinkauto.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * [AllowlistIconCache] 单元测试：验证异步 IO 线程加载、内存命中复用、
 * 缺失包哨兵缓存、有界 LRU 淘汰与协程取消处理。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AllowlistIconCacheTest {

    @Test
    fun `loads icons on injected io dispatcher instead of caller thread`() = runTest {
        val callerThreadName = Thread.currentThread().name
        val loaderThreadName = AtomicReference<String?>(null)
        val mainThreadCalls = AtomicInteger(0)

        val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "allowlist-icon-io-test")
        }
        try {
            val cache = AllowlistIconCache<String>(
                maxEntries = 16,
                ioDispatcher = ioExecutor.asCoroutineDispatcher(),
            )

            val loaded = cache.getOrLoad("com.example.maps") {
                val current = Thread.currentThread().name
                loaderThreadName.set(current)
                if (current == callerThreadName) {
                    mainThreadCalls.incrementAndGet()
                }
                "painter-maps"
            }

            assertEquals("painter-maps", loaded)
            assertEquals("allowlist-icon-io-test", loaderThreadName.get())
            assertEquals(0, mainThreadCalls.get())
        } finally {
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun `repeated lookups hit memory cache and reuse the exact same instance`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cache = AllowlistIconCache<Any>(maxEntries = 16, ioDispatcher = dispatcher)
        val loadCount = AtomicInteger(0)
        val painter = Any()

        assertEquals(AllowlistIconCache.LookupResult.NotLoaded, cache.lookup("com.example.music"))
        assertNull(cache.getIfPresent("com.example.music"))

        val first = cache.getOrLoad("com.example.music") {
            loadCount.incrementAndGet()
            painter
        }
        val second = cache.getOrLoad("com.example.music") {
            loadCount.incrementAndGet()
            Any()
        }

        assertSame(painter, first)
        assertSame(painter, second)
        assertSame(painter, cache.getIfPresent("com.example.music"))
        assertEquals(AllowlistIconCache.LookupResult.Present(painter), cache.lookup("com.example.music"))
        assertEquals(1, loadCount.get())
    }

    @Test
    fun `missing package result is cached with sentinel and does not repeat loader calls`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cache = AllowlistIconCache<String>(maxEntries = 16, ioDispatcher = dispatcher)
        val loadCount = AtomicInteger(0)

        val first = cache.getOrLoad("com.example.uninstalled") {
            loadCount.incrementAndGet()
            null
        }
        val second = cache.getOrLoad("com.example.uninstalled") {
            loadCount.incrementAndGet()
            "should-not-run"
        }

        assertNull(first)
        assertNull(second)
        assertNull(cache.getIfPresent("com.example.uninstalled"))
        assertEquals(AllowlistIconCache.LookupResult.Missing, cache.lookup("com.example.uninstalled"))
        assertEquals(1, loadCount.get())
    }

    @Test
    fun `bounded lru evicts least recently used entry and refreshes recency on access`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cache = AllowlistIconCache<String>(maxEntries = 2, ioDispatcher = dispatcher)

        cache.getOrLoad("pkg.a") { "icon-a" }
        cache.getOrLoad("pkg.b") { "icon-b" }

        // 访问 pkg.a 使其成为最近使用，接下来插入 pkg.c 时应淘汰 pkg.b。
        assertEquals("icon-a", cache.getIfPresent("pkg.a"))

        cache.getOrLoad("pkg.c") { "icon-c" }

        assertEquals(2, cache.size())
        assertEquals(AllowlistIconCache.LookupResult.Present("icon-a"), cache.lookup("pkg.a"))
        assertEquals(AllowlistIconCache.LookupResult.NotLoaded, cache.lookup("pkg.b"))
        assertEquals(AllowlistIconCache.LookupResult.Present("icon-c"), cache.lookup("pkg.c"))
    }

    @Test
    fun `cancelled coroutine skips loader and does not poison cache with missing sentinel`() = runTest {
        val ioDispatcher = StandardTestDispatcher(testScheduler)
        val cache = AllowlistIconCache<String>(maxEntries = 16, ioDispatcher = ioDispatcher)
        val loadCount = AtomicInteger(0)
        var cancelled = false

        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                cache.getOrLoad("com.example.fastfling") {
                    loadCount.incrementAndGet()
                    "painter-fastfling"
                }
            } catch (_: CancellationException) {
                cancelled = true
            }
        }

        // 在 IO 任务真正调度前取消协程，模拟快速滑动离屏。
        job.cancel()
        advanceUntilIdle()

        assertTrue(cancelled)
        assertEquals(0, loadCount.get())
        assertEquals(AllowlistIconCache.LookupResult.NotLoaded, cache.lookup("com.example.fastfling"))

        // 后续重新滑回屏幕时仍可正常加载。
        val loaded = cache.getOrLoad("com.example.fastfling") {
            loadCount.incrementAndGet()
            "painter-fastfling"
        }
        assertEquals("painter-fastfling", loaded)
        assertEquals(1, loadCount.get())
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects non-positive maxEntries`() {
        AllowlistIconCache<String>(maxEntries = 0)
    }
}
