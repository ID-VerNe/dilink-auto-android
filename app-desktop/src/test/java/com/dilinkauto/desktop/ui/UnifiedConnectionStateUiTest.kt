package com.dilinkauto.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.dilinkauto.desktop.SessionState
import com.dilinkauto.desktop.apps.AppEntry
import com.dilinkauto.protocol.AppCategory
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * 统一连接状态契约、导航栏状态与按钮启用、分阶段加载取消控制、以及应用启动器筛选与空态的单元测试与 UI 测试。
 */
class UnifiedConnectionStateUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `deriveDesktopConnectionUiState 正确推导四种连接阶段与控件权限`() {
        val unconfigured = deriveDesktopConnectionUiState(
            phoneHost = "   ",
            hasSession = false,
            sessionState = SessionState.IDLE,
            firstFrameReceived = false,
            inputConnected = false,
        )
        assertEquals(ConnectionPhase.UNCONFIGURED, unconfigured.phase)
        assertFalse(unconfigured.phoneControlsEnabled)
        assertFalse(unconfigured.canDisconnect)

        val connecting = deriveDesktopConnectionUiState(
            phoneHost = "192.168.43.1",
            hasSession = true,
            sessionState = SessionState.WAITING_VD,
            firstFrameReceived = false,
            inputConnected = false,
        )
        assertEquals(ConnectionPhase.CONNECTING, connecting.phase)
        assertFalse(connecting.phoneControlsEnabled)
        assertTrue(connecting.canDisconnect)

        val connected = deriveDesktopConnectionUiState(
            phoneHost = "192.168.43.1",
            hasSession = true,
            sessionState = SessionState.STREAMING,
            firstFrameReceived = true,
            inputConnected = true,
        )
        assertEquals(ConnectionPhase.CONNECTED, connected.phase)
        assertTrue(connected.phoneControlsEnabled)
        assertTrue(connected.canDisconnect)

        val disconnected = deriveDesktopConnectionUiState(
            phoneHost = "192.168.43.1",
            hasSession = false,
            sessionState = SessionState.DISCONNECTED,
            firstFrameReceived = false,
            inputConnected = false,
        )
        assertEquals(ConnectionPhase.DISCONNECTED, disconnected.phase)
        assertFalse(disconnected.phoneControlsEnabled)
        assertFalse(disconnected.canDisconnect)
    }

    @Test
    fun `NavRail 在连接中禁用手机控制键并展示连接中状态与断开按钮`() {
        var homeClicks = 0
        var disconnectClicks = 0
        val connectingState = deriveDesktopConnectionUiState(
            phoneHost = "192.168.43.1",
            hasSession = true,
            sessionState = SessionState.WAITING_VD,
            firstFrameReceived = false,
            inputConnected = false,
        )

        composeRule.setContent {
            Box(Modifier.size(width = 160.dp, height = 720.dp)) {
                NavRail(
                    view = DesktopView.MIRROR,
                    onSelectView = {},
                    onGoHome = { homeClicks++ },
                    onGoBack = {},
                    onGoRecent = {},
                    connectionState = connectingState,
                    onDisconnect = { disconnectClicks++ },
                )
            }
        }

        composeRule.onNodeWithText("连接中").assertIsDisplayed()
        composeRule.onNodeWithText("主页").assertIsNotEnabled()
        composeRule.onNodeWithText("返回").assertIsNotEnabled()
        composeRule.onNodeWithText("最近").assertIsNotEnabled()
        composeRule.onNodeWithText("断开").assertIsDisplayed().performClick()
        assertEquals(0, homeClicks)
        assertEquals(1, disconnectClicks)
    }

    @Test
    fun `NavRail 在已连接时启用手机控制键并在未连接时隐藏断开按钮`() {
        var homeClicks = 0
        val connectedState = deriveDesktopConnectionUiState(
            phoneHost = "192.168.43.1",
            hasSession = true,
            sessionState = SessionState.STREAMING,
            firstFrameReceived = true,
            inputConnected = true,
        )

        composeRule.setContent {
            Box(Modifier.size(width = 160.dp, height = 720.dp)) {
                NavRail(
                    view = DesktopView.APPS,
                    onSelectView = {},
                    onGoHome = { homeClicks++ },
                    onGoBack = {},
                    onGoRecent = {},
                    connectionState = connectedState,
                    onDisconnect = {},
                    navControlHint = "「主页」未发送：输入通道已断开",
                )
            }
        }

        composeRule.onNodeWithText("已连接").assertIsDisplayed()
        composeRule.onNodeWithText("主页").assertIsEnabled().performClick()
        composeRule.onNodeWithText("返回").assertIsEnabled()
        composeRule.onNodeWithText("最近").assertIsEnabled()
        composeRule.onNodeWithText("断开").assertIsDisplayed()
        composeRule.onNodeWithText("「主页」未发送：输入通道已断开").assertIsDisplayed()
        assertEquals(1, homeClicks)
    }

    @Test
    fun `NavRail 在未连接状态隐藏断开按钮并显示未连接徽标`() {
        val disconnectedState = deriveDesktopConnectionUiState(
            phoneHost = "192.168.43.1",
            hasSession = false,
            sessionState = SessionState.DISCONNECTED,
            firstFrameReceived = false,
            inputConnected = false,
        )

        composeRule.setContent {
            Box(Modifier.size(width = 160.dp, height = 720.dp)) {
                NavRail(
                    view = DesktopView.APPS,
                    onSelectView = {},
                    onGoHome = {},
                    onGoBack = {},
                    onGoRecent = {},
                    connectionState = disconnectedState,
                )
            }
        }

        composeRule.onNodeWithText("未连接").assertIsDisplayed()
        composeRule.onNodeWithText("断开").assertDoesNotExist()
    }

    @Test
    fun `StagedLoadingView 展示取消连接与连接设置按钮并响应点击`() {
        var cancelClicks = 0
        var changeHostClicks = 0

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            Box(Modifier.size(width = 800.dp, height = 600.dp)) {
                StagedLoadingView(
                    phoneHost = "192.168.43.1",
                    sessionState = SessionState.WAITING_VD,
                    firstFrameReceived = false,
                    sessionGeneration = 1,
                    onCancel = { cancelClicks++ },
                    onChangeHost = { changeHostClicks++ },
                )
            }
        }
        composeRule.mainClock.advanceTimeByFrame()

        composeRule.onNodeWithText("取消连接").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("连接设置").assertIsDisplayed().performClick()
        assertEquals(1, cancelClicks)
        assertEquals(1, changeHostClicks)
    }

    @Test
    fun `AppGridView 按连接状态展示空态文案并触发对应恢复操作`() {
        var reconnectClicks = 0
        val disconnectedState = deriveDesktopConnectionUiState(
            phoneHost = "192.168.43.1",
            hasSession = false,
            sessionState = SessionState.DISCONNECTED,
            firstFrameReceived = false,
            inputConnected = false,
        )

        assertEquals("连接设置", resolveAppGridEmptyState(DesktopConnectionUiState.Unconfigured).actionLabel)
        assertEquals(
            "查看连接进度",
            resolveAppGridEmptyState(
                deriveDesktopConnectionUiState("192.168.43.1", true, SessionState.CONNECTING, false, false),
            ).actionLabel,
        )
        assertEquals("重新连接", resolveAppGridEmptyState(disconnectedState).actionLabel)
        assertEquals(
            "手机上还没有可启动的应用",
            resolveAppGridEmptyState(
                deriveDesktopConnectionUiState("192.168.43.1", true, SessionState.STREAMING, true, true),
            ).title,
        )

        composeRule.setContent {
            Box(Modifier.size(width = 800.dp, height = 600.dp)) {
                AppGridView(
                    apps = emptyList(),
                    onLaunch = {},
                    connectionState = disconnectedState,
                    onReconnect = { reconnectClicks++ },
                )
            }
        }

        composeRule.onNodeWithText("当前未连接到手机").assertIsDisplayed()
        composeRule.onNodeWithText("重新连接").assertIsDisplayed().performClick()
        assertEquals(1, reconnectClicks)
    }

    @Test
    fun `AppGridView 支持搜索与分类筛选及清除筛选恢复`() {
        val sampleApps = listOf(
            AppEntry("com.autonavi.minimap", "高德地图", AppCategory.NAVIGATION),
            AppEntry("com.tencent.qqmusic", "QQ音乐", AppCategory.MUSIC),
            AppEntry("com.tencent.mm", "微信", AppCategory.COMMUNICATION),
            AppEntry("tv.danmaku.bili", "哔哩哔哩", AppCategory.OTHER),
        )
        val connectedState = deriveDesktopConnectionUiState(
            phoneHost = "192.168.43.1",
            hasSession = true,
            sessionState = SessionState.STREAMING,
            firstFrameReceived = true,
            inputConnected = true,
        )

        // 纯函数筛选断言
        assertEquals(listOf("高德地图"), filterApps(sampleApps, "", AppCategoryFilter.NAVIGATION).map { it.appName })
        assertEquals(listOf("QQ音乐"), filterApps(sampleApps, "音乐", AppCategoryFilter.ALL).map { it.appName })
        assertTrue(filterApps(sampleApps, "不存在", AppCategoryFilter.ALL).isEmpty())

        composeRule.setContent {
            Box(Modifier.size(width = 900.dp, height = 600.dp)) {
                AppGridView(
                    apps = sampleApps,
                    onLaunch = {},
                    connectionState = connectedState,
                )
            }
        }

        // 切到「导航」分类：只留高德地图
        composeRule.onNodeWithText("导航").performClick()
        composeRule.onNodeWithText("高德地图").assertIsDisplayed()
        composeRule.onNodeWithText("QQ音乐").assertDoesNotExist()

        // 在「导航」分类下输入不匹配的关键词 → 出现空匹配与「清除筛选」按钮
        composeRule.onNodeWithContentDescription("搜索应用").performTextInput("QQ")
        composeRule.onNodeWithText("没有匹配的应用").assertIsDisplayed()
        composeRule.onNodeWithText("清除筛选").assertIsDisplayed().performClick()

        // 清除筛选后全部应用恢复显示
        composeRule.onNodeWithText("高德地图").assertIsDisplayed()
        composeRule.onNodeWithText("QQ音乐").assertIsDisplayed()
        composeRule.onNodeWithText("微信").assertIsDisplayed()
        composeRule.onNodeWithText("哔哩哔哩").assertIsDisplayed()
    }

    @Test
    fun `AppGridView 离线保留缓存应用列表，展示恢复横幅并禁用磁贴点击`() {
        val sampleApps = listOf(
            AppEntry("com.autonavi.minimap", "高德地图", AppCategory.NAVIGATION),
            AppEntry("com.tencent.qqmusic", "QQ音乐", AppCategory.MUSIC),
        )
        val launched = mutableListOf<String>()
        var reconnectClicks = 0
        val disconnectedState = deriveDesktopConnectionUiState(
            phoneHost = "192.168.43.1",
            hasSession = false,
            sessionState = SessionState.DISCONNECTED,
            firstFrameReceived = false,
            inputConnected = false,
        )

        composeRule.setContent {
            Box(Modifier.size(width = 900.dp, height = 600.dp)) {
                AppGridView(
                    apps = sampleApps,
                    onLaunch = { launched += it },
                    connectionState = disconnectedState,
                    onReconnect = { reconnectClicks++ },
                )
            }
        }

        // 保留应用列表可浏览、可筛选，同时展示内联离线横幅与重新连接按钮
        composeRule.onNodeWithText("高德地图").assertIsDisplayed().assertIsNotEnabled()
        composeRule.onNodeWithText("QQ音乐").assertIsDisplayed().assertIsNotEnabled()
        composeRule.onNodeWithText("当前未连接到手机").assertIsDisplayed()
        composeRule.onNodeWithText("高德地图").performClick()
        assertTrue("离线状态下点击缓存应用磁贴不得触发 onLaunch", launched.isEmpty())

        composeRule.onNodeWithText("重新连接").assertIsDisplayed().performClick()
        assertEquals(1, reconnectClicks)
    }

    @Test
    fun `AppGridView 连接中禁用缓存磁贴并支持查看连接进度，已连接支持启动与失败内联提示`() {
        val sampleApps = listOf(
            AppEntry("com.autonavi.minimap", "高德地图", AppCategory.NAVIGATION),
        )
        var progressClicks = 0
        val connectingState = deriveDesktopConnectionUiState(
            phoneHost = "192.168.43.1",
            hasSession = true,
            sessionState = SessionState.WAITING_VD,
            firstFrameReceived = false,
            inputConnected = false,
        )

        composeRule.setContent {
            Box(Modifier.size(width = 900.dp, height = 600.dp)) {
                AppGridView(
                    apps = sampleApps,
                    onLaunch = {},
                    connectionState = connectingState,
                    onInspectProgress = { progressClicks++ },
                    launchHint = "「高德地图」启动未发送：控制通道暂未就绪，请稍后重试",
                )
            }
        }

        composeRule.onNodeWithText("高德地图").assertIsDisplayed().assertIsNotEnabled()
        composeRule.onNodeWithText("正在连接手机").assertIsDisplayed()
        composeRule.onNodeWithText("「高德地图」启动未发送：控制通道暂未就绪，请稍后重试").assertIsDisplayed()
        composeRule.onNodeWithText("查看连接进度").assertIsDisplayed().performClick()
        assertEquals(1, progressClicks)
    }

    @Test
    fun renderAppsConnectedView_succeeds() {
        val connectedState = deriveDesktopConnectionUiState(
            phoneHost = "192.168.43.1",
            hasSession = true,
            sessionState = SessionState.STREAMING,
            firstFrameReceived = true,
            inputConnected = true,
        )
        val apps = listOf(
            AppEntry("com.autonavi.minimap", "高德地图", AppCategory.NAVIGATION),
            AppEntry("com.baidu.BaiduMap", "百度地图", AppCategory.NAVIGATION),
            AppEntry("com.tencent.qqmusic", "QQ音乐", AppCategory.MUSIC),
            AppEntry("com.netease.cloudmusic", "网易云音乐", AppCategory.MUSIC),
            AppEntry("com.tencent.mm", "微信", AppCategory.COMMUNICATION),
            AppEntry("com.alibaba.android.rimet", "钉钉", AppCategory.COMMUNICATION),
            AppEntry("tv.danmaku.bili", "哔哩哔哩", AppCategory.OTHER),
            AppEntry("com.ximalaya.ting.android", "喜马拉雅", AppCategory.MUSIC),
        )
        renderAndSave("dilink-apps-connected.png") {
            Row(Modifier.fillMaxSize().background(Palette.Backdrop)) {
                NavRail(
                    view = DesktopView.APPS,
                    onSelectView = {},
                    onGoHome = {},
                    onGoBack = {},
                    onGoRecent = {},
                    connectionState = connectedState,
                    onDisconnect = {},
                )
                Box(Modifier.fillMaxSize()) {
                    AppGridView(apps = apps, onLaunch = {}, connectionState = connectedState)
                }
            }
        }
    }

    @Test
    fun renderStagedLoadingAndDisconnectedApps_succeeds() {
        val connectingState = deriveDesktopConnectionUiState(
            phoneHost = "192.168.43.1",
            hasSession = true,
            sessionState = SessionState.WAITING_VD,
            firstFrameReceived = false,
            inputConnected = false,
        )
        val disconnectedState = deriveDesktopConnectionUiState(
            phoneHost = "192.168.43.1",
            hasSession = false,
            sessionState = SessionState.DISCONNECTED,
            firstFrameReceived = false,
            inputConnected = false,
        )
        renderAndSave("dilink-loading-cancel.png") {
            Row(Modifier.fillMaxSize().background(Palette.Backdrop)) {
                NavRail(
                    view = DesktopView.MIRROR,
                    onSelectView = {},
                    onGoHome = {},
                    onGoBack = {},
                    onGoRecent = {},
                    connectionState = connectingState,
                    onDisconnect = {},
                )
                Box(Modifier.fillMaxSize()) {
                    StagedLoadingView(
                        phoneHost = "192.168.43.1",
                        sessionState = SessionState.WAITING_VD,
                        firstFrameReceived = false,
                        sessionGeneration = 1,
                        onCancel = {},
                        onChangeHost = {},
                    )
                }
            }
        }
        renderAndSave("dilink-apps-disconnected.png") {
            Row(Modifier.fillMaxSize().background(Palette.Backdrop)) {
                NavRail(
                    view = DesktopView.APPS,
                    onSelectView = {},
                    onGoHome = {},
                    onGoBack = {},
                    onGoRecent = {},
                    connectionState = disconnectedState,
                )
                Box(Modifier.fillMaxSize()) {
                    AppGridView(apps = emptyList(), onLaunch = {}, connectionState = disconnectedState)
                }
            }
        }
    }

    @Test
    fun renderAppsCachedOffline_succeeds() {
        val disconnectedState = deriveDesktopConnectionUiState(
            phoneHost = "192.168.43.1",
            hasSession = false,
            sessionState = SessionState.DISCONNECTED,
            firstFrameReceived = false,
            inputConnected = false,
        )
        renderAndSave("dilink-apps-cached-offline.png") {
            val cachedApps = listOf(
                AppEntry("com.autonavi.minimap", "高德地图", AppCategory.NAVIGATION),
                AppEntry("com.tencent.qqmusic", "QQ音乐", AppCategory.MUSIC),
                AppEntry("com.tencent.mm", "微信", AppCategory.COMMUNICATION),
                AppEntry("tv.danmaku.bili", "哔哩哔哩", AppCategory.OTHER),
            )
            Row(Modifier.fillMaxSize().background(Palette.Backdrop)) {
                NavRail(
                    view = DesktopView.APPS,
                    onSelectView = {},
                    onGoHome = {},
                    onGoBack = {},
                    onGoRecent = {},
                    connectionState = disconnectedState,
                )
                Box(Modifier.fillMaxSize()) {
                    AppGridView(apps = cachedApps, onLaunch = {}, connectionState = disconnectedState)
                }
            }
        }
    }

    private fun renderAndSave(
        fileName: String,
        content: @androidx.compose.runtime.Composable () -> Unit,
    ) {
        val bytes = renderScene(1280, 800, content)
        assertTrue("$fileName 渲染输出不应为空", bytes.isNotEmpty())
        val outDir = (System.getProperty("screenshotDir") ?: System.getenv("SCREENSHOT_DIR"))
            ?.takeIf { it.isNotBlank() }
            ?.let(::File)
        outDir?.mkdirs()
        outDir?.let { File(it, fileName).writeBytes(bytes) }
    }

    private fun renderScene(
        width: Int,
        height: Int,
        content: @androidx.compose.runtime.Composable () -> Unit,
    ): ByteArray {
        val scene = ImageComposeScene(
            width = width,
            height = height,
            density = Density(1f),
            content = content,
        )
        return try {
            val image = scene.render()
            val data = image.encodeToData(EncodedImageFormat.PNG)
                ?: error("PNG 编码失败")
            data.bytes
        } finally {
            scene.close()
        }
    }
}
