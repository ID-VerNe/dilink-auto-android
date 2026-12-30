package com.dilinkauto.server.ui.screen

import com.dilinkauto.protocol.TextInput
import com.dilinkauto.server.ui.InfoChip
import com.dilinkauto.server.ui.InfoChipList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 壳层状态流下沉、回调稳定化与可跳过容器的回归钉子。
 *
 * app-server 无 Compose UI 测试依赖，结合 [TextInputUiHolder] / [InfoChipList] 的
 * 行为单测与源码级契约断言，钉住：
 *  1. `CarShell` 根部只收集壳层路由状态，高频流（时间/天气/电量/空调/视频就绪/状态文案/应用详情）
 *     与文本输入流全部下沉到叶子宿主；
 *  2. `phoneTextInputSupported` / `textInputState` 不在 `CarShell` 根部与 `CarTextInputOverlay` 重复收集；
 *  3. `InfoChipColumn` / `InfoBar` / `PersistentNavBar` 接收 `@Immutable InfoChipList` 而非裸 `List<InfoChip>`；
 *  4. `AppTile` 接收稳定回调引用（`(String) -> Unit` / `(AppTileData) -> Unit`），不在列表项内捕获不稳定 `AppInfo`。
 */
class CarShellRecompositionScopeTest {

    private val shellSrc = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/CarShell.kt")
    private val textInputOverlaySrc = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/CarTextInputOverlay.kt")
    private val infoBarSrc = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/InfoBar.kt")
    private val navBarSrc = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/nav/PersistentNavBar.kt")
    private val homeSrc = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/HomeScreen.kt")

    @Test
    fun `TextInputUiHolder tracks entry visibility and toggle state across HOME and APP`() {
        val holder = TextInputUiHolder(
            initialPhoneSupported = true,
            initialTextInputState = TextInput.STATE_READY,
        )
        assertFalse(holder.entryVisible(onAppScreen = false))
        assertTrue(holder.entryVisible(onAppScreen = true))

        assertFalse(holder.requested)
        holder.toggleRequested()
        assertTrue(holder.requested)
        holder.toggleRequested()
        assertFalse(holder.requested)

        holder.textInputState = TextInput.STATE_FAILED
        assertFalse(holder.entryVisible(onAppScreen = true))

        holder.textInputState = TextInput.STATE_READY
        holder.phoneSupported = false
        assertFalse(holder.entryVisible(onAppScreen = true))
    }

    @Test
    fun `InfoChipList wraps chip items with value equality and emptiness helper`() {
        assertTrue(InfoChipList.Empty.isEmpty)
        val a = InfoChipList(listOf(InfoChip("12:00"), InfoChip("86%")))
        val b = InfoChipList(listOf(InfoChip("12:00"), InfoChip("86%")))
        assertFalse(a.isEmpty)
        assertEquals(a, b)
    }

    @Test
    fun `CarShell root collects only routing state and delegates high-frequency flows to leaf hosts`() {
        val rootBody = extractFunctionBody(shellSrc, "fun CarShell(")

        assertTrue("CarShell 根部应收集 service.state", rootBody.contains("service.state.collectAsState()"))
        assertTrue("CarShell 根部应监听 service.appList 非空态", rootBody.contains("service.appList"))

        val forbiddenInRoot = listOf(
            "service.timeState.collectAsState",
            "service.weatherState.collectAsState",
            "service.phoneStatusState.collectAsState",
            "service.acState.collectAsState",
            "service.videoReady.collectAsState",
            "service.statusMessage.collectAsState",
            "service.connectionFeedback.collectAsState",
            "service.videoRecoveryAlert.collectAsState",
            "service.appInfoData.collectAsState",
            "service.phoneTextInputSupported.collectAsState",
            "service.textInputState.collectAsState",
        )
        for (token in forbiddenInRoot) {
            assertFalse("CarShell 根部不得直接收集 $token", rootBody.contains(token))
        }

        // 叶子宿主必须存在并各自承接对应流收集
        assertTrue(shellSrc.contains("private fun InfoChipHost("))
        assertTrue(shellSrc.contains("internal class RailChipMetricsHolder"))
        assertTrue(shellSrc.contains("private fun AppInfoDialogHost("))
        assertTrue(shellSrc.contains("private fun AcControlSheetHost("))
        assertTrue(shellSrc.contains("private fun VideoWaitOverlay("))
        assertTrue(shellSrc.contains("private fun TextInputStateSync("))
    }

    @Test
    fun `text input flows are collected once without duplication in CarTextInputOverlay`() {
        assertFalse(
            "CarTextInputOverlay 不得重复收集 service.phoneTextInputSupported",
            textInputOverlaySrc.contains("service.phoneTextInputSupported.collectAsState"),
        )
        assertFalse(
            "CarTextInputOverlay 不得重复收集 service.textInputState",
            textInputOverlaySrc.contains("service.textInputState.collectAsState"),
        )
        assertEquals(
            "phoneTextInputSupported 应在 TextInputStateSync 中单点收集",
            1,
            Regex("""service\.phoneTextInputSupported\.collect\b""").findAll(shellSrc).count(),
        )
        assertEquals(
            "textInputState 应在 TextInputStateSync 中单点收集",
            1,
            Regex("""service\.textInputState\.collect\b""").findAll(shellSrc).count(),
        )
    }

    @Test
    fun `InfoChipColumn InfoBar and PersistentNavBar accept Immutable InfoChipList instead of raw List`() {
        assertTrue(infoBarSrc.contains("@Immutable\ndata class InfoChipList"))
        assertTrue(infoBarSrc.contains("fun InfoChipColumn(chips: InfoChipList"))
        assertTrue(infoBarSrc.contains("fun InfoBar(chips: InfoChipList"))
        assertFalse(infoBarSrc.contains("chips: List<InfoChip>"))
        assertTrue(navBarSrc.contains("chips: InfoChipList"))
        assertFalse(navBarSrc.contains("chips: List<InfoChip>"))
    }

    @Test
    fun `AppTile accepts stable callback references and AppGrid avoids per-item AppInfo lambdas`() {
        assertTrue(homeSrc.contains("val togglePin = remember(pinnedRepo)"))
        assertTrue(homeSrc.contains("onClick: (String) -> Unit"))
        assertTrue(homeSrc.contains("onUninstall: (AppTileData) -> Unit"))
        assertTrue(homeSrc.contains("onAppInfo: (String) -> Unit"))
        assertTrue(homeSrc.contains("onTogglePin: (String) -> Unit"))
        assertFalse(homeSrc.contains("onClick = { onAppClick(app.packageName) }"))
        assertFalse(homeSrc.contains("onAppInfo = { onAppInfo(app.packageName) }"))
        assertFalse(homeSrc.contains("onTogglePin = { togglePin(app.packageName) }"))
    }

    @Test
    fun `CarContentArea delegates media flows to leaf hosts and CarShell remembers navigation callbacks`() {
        val contentAreaBody = extractFunctionBody(shellSrc, "fun CarContentArea(")
        assertFalse(
            "CarContentArea 不得直接收集 service.mediaMetadata",
            contentAreaBody.contains("service.mediaMetadata.collectAsState"),
        )
        assertFalse(
            "CarContentArea 不得直接收集 service.playbackState",
            contentAreaBody.contains("service.playbackState.collectAsState"),
        )
        assertTrue(shellSrc.contains("private fun DockedNowPlayingHost("))
        assertTrue(shellSrc.contains("private fun OverlayNowPlayingHost("))

        val rootBody = extractFunctionBody(shellSrc, "fun CarShell(")
        assertTrue(
            "CarShell 的 togglePin 必须使用 remember(pinnedRepo)",
            rootBody.contains("val togglePin: (String) -> Unit = remember(pinnedRepo)"),
        )
        assertTrue(
            "CarShell 的 launchApp 必须使用 remember(service)",
            rootBody.contains("val launchApp: (String) -> Unit = remember(service)"),
        )
        assertTrue(
            "CarShell 的 onRecent 必须使用 remember(service)",
            rootBody.contains("val onRecent: () -> Unit = remember(service)"),
        )
    }

    @Test
    fun `HomeUtilityHeader passes remembered onCheckedChange to LabeledSwitchRow`() {
        val headerBody = extractFunctionBody(homeSrc, "private fun HomeUtilityHeader(")
        assertTrue(
            "HomeUtilityHeader 必须将 remembered onCheckedChange 传入 LabeledSwitchRow",
            headerBody.contains("onCheckedChange = onCheckedChange"),
        )
        assertFalse(
            "HomeUtilityHeader 不得在 LabeledSwitchRow 中传未记忆化的内联 lambda",
            headerBody.contains("onCheckedChange = { visible -> service.setPhoneScreenHidden(!visible) }"),
        )
    }

    private fun extractFunctionBody(source: String, signaturePrefix: String): String {
        val start = source.indexOf(signaturePrefix)
        require(start >= 0) { "找不到函数签名: $signaturePrefix" }
        val openBrace = source.indexOf('{', start)
        require(openBrace >= 0) { "找不到函数体左大括号: $signaturePrefix" }
        var depth = 0
        for (i in openBrace until source.length) {
            when (source[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return source.substring(openBrace, i + 1)
                }
            }
        }
        error("函数体大括号未闭合: $signaturePrefix")
    }

    private fun sourceOf(relativePath: String): String {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
        }
        error("找不到 $relativePath —— 测试工作目录：${File(".").absolutePath}")
    }
}
