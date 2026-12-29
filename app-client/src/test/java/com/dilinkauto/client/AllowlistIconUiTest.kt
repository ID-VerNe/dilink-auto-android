package com.dilinkauto.client

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.dilinkauto.client.ui.DiLinkAutoTheme
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * [AllowlistAppIcon] 与 [AllowlistScreen] 异步图标加载回归测试：
 * 验证零主线程加载、缓存命中复用、缺失包回退哨兵、离屏取消不污染缓存，
 * 以及 150 行列表滚动时图标加载完全位于后台且受 LRU 上界约束。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class AllowlistIconUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun testPainter(): BitmapPainter {
        val bmp = Bitmap.createBitmap(TEST_BITMAP_PX, TEST_BITMAP_PX, Bitmap.Config.ARGB_8888)
        return BitmapPainter(bmp.asImageBitmap())
    }

    /** 受控等待：轮询重组/空闲，直到指定 testTag 的节点出现在语义树中（issue #544）。 */
    private fun waitForTagPresent(tag: String) {
        composeRule.waitUntil(timeoutMillis = WAIT_TIMEOUT_MS) {
            composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    /** 受控等待：轮询重组/空闲，直到指定 testTag 的节点从语义树中消失（issue #544）。 */
    private fun waitForTagAbsent(tag: String) {
        composeRule.waitUntil(timeoutMillis = WAIT_TIMEOUT_MS) {
            composeRule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun allowlistAppIconLoadsOffMainThreadAndRendersImage() {
        val ioExecutor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "allowlist-ui-io-1")
            }
        try {
            val cache =
                AllowlistIconCache<BitmapPainter>(
                    ioDispatcher = ioExecutor.asCoroutineDispatcher(),
                )
            val ranOnMainThread = AtomicBoolean(false)
            val loaderThread = AtomicReference<String?>(null)
            val loadCount = AtomicInteger(0)
            val pkg = "com.example.maps"

            composeRule.setContent {
                DiLinkAutoTheme {
                    AllowlistAppIcon(
                        pkg = pkg,
                        iconCache = cache,
                        loadIcon = {
                            if (Looper.getMainLooper().isCurrentThread) {
                                ranOnMainThread.set(true)
                            }
                            loaderThread.set(Thread.currentThread().name)
                            loadCount.incrementAndGet()
                            testPainter()
                        },
                    )
                }
            }

            composeRule.waitUntil(timeoutMillis = WAIT_TIMEOUT_MS) {
                composeRule
                    .onAllNodesWithTag("$ALLOWLIST_ICON_IMAGE_TAG_PREFIX$pkg", useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }

            composeRule
                .onNodeWithTag("$ALLOWLIST_ICON_IMAGE_TAG_PREFIX$pkg", useUnmergedTree = true)
                .assertIsDisplayed()
            assertFalse("loadIcon 不应在主线程执行", ranOnMainThread.get())
            assertTrue(
                "loadIcon 应在注入的后台线程执行，实际=${loaderThread.get()}",
                loaderThread.get()?.startsWith("allowlist-ui-io-1") == true,
            )
            assertEquals(1, loadCount.get())
        } finally {
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun allowlistAppIconReusesCachedPainterAcrossDisposalsWithZeroExtraLoads() {
        val ioExecutor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "allowlist-ui-io-2")
            }
        try {
            val cache =
                AllowlistIconCache<BitmapPainter>(
                    ioDispatcher = ioExecutor.asCoroutineDispatcher(),
                )
            val loadCount = AtomicInteger(0)
            val pkg = "com.example.music"
            val imageTag = "$ALLOWLIST_ICON_IMAGE_TAG_PREFIX$pkg"
            var visible by mutableStateOf(true)

            // issue #544：本用例验证「已缓存 Painter 跨离屏/回屏复用」，先在注入的 IO 线程预热缓存，
            // 使 AllowlistAppIcon 的 LaunchedEffect 同步命中缓存、不触发 withContext(ioDispatcher)
            // 在 IO 线程恢复并重放 Compose apply 通知（该交错是 CI 偶发 CalledFromWrongThreadException 的根因）。
            runBlocking(ioExecutor.asCoroutineDispatcher()) {
                cache.getOrLoad(pkg) {
                    loadCount.incrementAndGet()
                    testPainter()
                }
            }
            assertEquals(1, loadCount.get())

            composeRule.setContent {
                DiLinkAutoTheme {
                    if (visible) {
                        AllowlistAppIcon(
                            pkg = pkg,
                            iconCache = cache,
                            loadIcon = {
                                loadCount.incrementAndGet()
                                testPainter()
                            },
                        )
                    }
                }
            }

            waitForTagPresent(imageTag)
            assertEquals(1, loadCount.get())

            // 模拟滚出屏幕再滚回屏幕：应同步命中缓存，零额外加载且首帧直接绘制 Image。
            // 状态切换统一经 runOnUiThread 提交，并以节点消失/出现作为切换已生效的判据（issue #544）。
            composeRule.runOnUiThread { visible = false }
            waitForTagAbsent(imageTag)
            composeRule.runOnUiThread { visible = true }
            waitForTagPresent(imageTag)
            composeRule.waitForIdle()

            composeRule.onNodeWithTag(imageTag, useUnmergedTree = true).assertIsDisplayed()
            assertEquals(1, loadCount.get())
        } finally {
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun allowlistAppIconMissingPackageShowsFallbackOnceAndCachesSentinel() {
        val ioExecutor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "allowlist-ui-io-3")
            }
        try {
            val cache =
                AllowlistIconCache<BitmapPainter>(
                    ioDispatcher = ioExecutor.asCoroutineDispatcher(),
                )
            val loadCount = AtomicInteger(0)
            val pkg = "com.example.missing"
            val fallbackTag = "$ALLOWLIST_ICON_FALLBACK_TAG_PREFIX$pkg"
            var visible by mutableStateOf(true)

            composeRule.setContent {
                DiLinkAutoTheme {
                    if (visible) {
                        AllowlistAppIcon(
                            pkg = pkg,
                            iconCache = cache,
                            loadIcon = {
                                loadCount.incrementAndGet()
                                null
                            },
                        )
                    }
                }
            }

            composeRule.waitUntil(timeoutMillis = WAIT_TIMEOUT_MS) {
                cache.lookup(pkg) == AllowlistIconCache.LookupResult.Missing
            }

            composeRule.onNodeWithTag(fallbackTag, useUnmergedTree = true).assertIsDisplayed()
            assertEquals(1, loadCount.get())

            // 重新进入组合时直接命中 Missing 哨兵，不再重复调用 loader（状态切换经 runOnUiThread）
            composeRule.runOnUiThread { visible = false }
            waitForTagAbsent(fallbackTag)
            composeRule.runOnUiThread { visible = true }
            waitForTagPresent(fallbackTag)
            composeRule.waitForIdle()

            composeRule.onNodeWithTag(fallbackTag, useUnmergedTree = true).assertIsDisplayed()
            assertEquals(1, loadCount.get())
        } finally {
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun allowlistAppIconDisposalCancelsInFlightLoadWithoutCachingMissingSentinel() {
        val ioExecutor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "allowlist-ui-io-4")
            }
        val blockerStarted = CountDownLatch(1)
        val releaseBlocker = CountDownLatch(1)
        try {
            // 先占用单线程 IO 执行器，使后续 getOrLoad 在切线程排队期间可被离屏销毁取消
            ioExecutor.execute {
                blockerStarted.countDown()
                releaseBlocker.await(WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            }
            assertTrue(blockerStarted.await(WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS))

            val cache =
                AllowlistIconCache<BitmapPainter>(
                    ioDispatcher = ioExecutor.asCoroutineDispatcher(),
                )
            val loadCount = AtomicInteger(0)
            val pkg = "com.example.fastfling"
            var visible by mutableStateOf(true)

            composeRule.setContent {
                DiLinkAutoTheme {
                    if (visible) {
                        AllowlistAppIcon(
                            pkg = pkg,
                            iconCache = cache,
                            loadIcon = {
                                loadCount.incrementAndGet()
                                testPainter()
                            },
                        )
                    }
                }
            }
            composeRule.waitForIdle()

            // 在 IO 线程开始执行加载前移除组件，模拟快速滑动离屏
            composeRule.runOnUiThread { visible = false }
            waitForTagAbsent("$ALLOWLIST_ICON_FALLBACK_TAG_PREFIX$pkg")
            composeRule.waitForIdle()

            releaseBlocker.countDown()
            val drained = CountDownLatch(1)
            ioExecutor.execute { drained.countDown() }
            assertTrue(drained.await(WAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS))

            assertEquals(0, loadCount.get())
            assertEquals(
                "取消的加载不得写入 Missing 哨兵",
                AllowlistIconCache.LookupResult.NotLoaded,
                cache.lookup(pkg),
            )

            // 后续重新滑回屏幕时仍可正常加载并显示图标
            composeRule.runOnUiThread { visible = true }
            waitForTagPresent("$ALLOWLIST_ICON_IMAGE_TAG_PREFIX$pkg")
            assertEquals(1, loadCount.get())
        } finally {
            releaseBlocker.countDown()
            ioExecutor.shutdownNow()
        }
    }

    private fun installSimulatedLauncherApps(
        count: Int,
        mainThreadLoads: AtomicInteger,
        backgroundLoads: AtomicInteger,
        loadedPackages: MutableSet<String>,
    ) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val shadowPm = shadowOf(context.packageManager)
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        for (i in 0 until count) {
            val pkg = "com.example.allowlist.app%03d".format(i)
            val label = "AllowApp %03d".format(i)
            val appInfo =
                ApplicationInfo().apply {
                    packageName = pkg
                    nonLocalizedLabel = label
                }
            val activityInfo =
                ActivityInfo().apply {
                    packageName = pkg
                    name = "$pkg.MainActivity"
                    applicationInfo = appInfo
                    nonLocalizedLabel = label
                }
            val pkgInfo =
                PackageInfo().apply {
                    packageName = pkg
                    applicationInfo = appInfo
                    activities = arrayOf(activityInfo)
                }
            shadowPm.installPackage(pkgInfo)
            val resolveInfo =
                ResolveInfo().apply {
                    this.activityInfo = activityInfo
                    nonLocalizedLabel = label
                }
            @Suppress("DEPRECATION")
            shadowPm.addResolveInfoForIntent(launcherIntent, resolveInfo)
            shadowPm.setApplicationIcon(
                pkg,
                object : ColorDrawable(Color.BLUE) {
                    override fun draw(canvas: Canvas) {
                        super.draw(canvas)
                        if (Looper.getMainLooper().isCurrentThread) {
                            mainThreadLoads.incrementAndGet()
                        } else {
                            backgroundLoads.incrementAndGet()
                            loadedPackages.add(pkg)
                        }
                    }
                },
            )
        }
    }

    @Test
    fun allowlistScreenScrollPass150RowsLoadsIconsOffMainThreadWithinLruBound() {
        val mainThreadLoads = AtomicInteger(0)
        val backgroundLoads = AtomicInteger(0)
        val loadedPackages = Collections.synchronizedSet(mutableSetOf<String>())
        installSimulatedLauncherApps(
            count = SIMULATED_APP_COUNT,
            mainThreadLoads = mainThreadLoads,
            backgroundLoads = backgroundLoads,
            loadedPackages = loadedPackages,
        )

        composeRule.setContent {
            DiLinkAutoTheme {
                Box(Modifier.size(width = 360.dp, height = 640.dp)) {
                    AllowlistScreen(onBack = {})
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = WAIT_TIMEOUT_MS) {
            composeRule.onAllNodesWithText("AllowApp 000").fetchSemanticsNodes().isNotEmpty()
        }

        val listNode = composeRule.onNode(hasScrollAction())
        for (idx in SCROLL_STOP_INDICES) {
            listNode.performScrollToIndex(idx)
            composeRule.waitForIdle()
        }

        composeRule.waitUntil(timeoutMillis = WAIT_TIMEOUT_MS) {
            backgroundLoads.get() > 0
        }

        val loadsAfterFirstPass = backgroundLoads.get()

        // 在同一 LRU 窗口内回滚已访问过的顶部行，确认命中缓存且无主线程加载
        listNode.performScrollToIndex(0)
        composeRule.waitForIdle()

        assertEquals(
            "主线程图标光栅化次数应为 0，实际=${mainThreadLoads.get()}",
            0,
            mainThreadLoads.get(),
        )
        assertTrue(
            "后台应至少加载了可见应用图标，实际=${backgroundLoads.get()}",
            loadsAfterFirstPass > 0,
        )
        assertTrue(
            "后台唯一加载包数应不超过 128 条 LRU 缓存上限或可见窗口，实际=${loadedPackages.size}",
            loadedPackages.size <= AllowlistIconCache.DEFAULT_MAX_ENTRIES,
        )
        assertEquals(
            "在 LRU 窗口内回滚顶部行不应触发重复加载",
            loadsAfterFirstPass,
            backgroundLoads.get(),
        )
    }

    private companion object {
        const val TEST_BITMAP_PX = 4
        const val WAIT_TIMEOUT_MS = 5_000L
        const val SIMULATED_APP_COUNT = 150
        val SCROLL_STOP_INDICES = listOf(0, 15, 30, 45, 60, 75, 90, 105, 120, 135, 149, 120, 90)
    }
}
