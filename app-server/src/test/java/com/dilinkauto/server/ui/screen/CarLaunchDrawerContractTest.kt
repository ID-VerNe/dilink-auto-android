package com.dilinkauto.server.ui.screen

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 启动页设置抽屉、480dp 横屏断点、48dp 预设按钮与文案去术语化的源码契约测试。
 */
class CarLaunchDrawerContractTest {

    private val screenSrc = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/CarLaunchScreen.kt")
    private val settingsSrc = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/screen/CarLaunchSettings.kt")
    private val enStrings = sourceOf("app-server/src/main/res/values/strings.xml")
    private val zhCnStrings = sourceOf("app-server/src/main/res/values-zh-rCN/strings.xml")
    private val zhStrings = sourceOf("app-server/src/main/res/values-zh/strings.xml")

    @Test
    fun `wide breakpoint is lowered to 480dp with tighter outer padding`() {
        assertTrue(
            "宽屏断点必须降到 480.dp，以在 533x333dp 车机上启用双列横屏",
            screenSrc.contains("maxWidth >= 480.dp") || screenSrc.contains("maxWidth > 480.dp"),
        )
        assertFalse("不应再保留旧的 700.dp 宽屏断点", screenSrc.contains("700.dp"))
        assertFalse("不应再保留旧的 40.dp 根容器外边距", screenSrc.contains(".padding(40.dp)"))
        assertTrue("宽屏/窄屏外边距应使用 24.dp / 16.dp", screenSrc.contains("if (isWide) 24.dp else 16.dp"))
    }

    @Test
    fun `ConnectionStatusCard is focused and delegates tuning settings to the drawer`() {
        val statusCardBody = screenSrc
            .substringAfter("private fun ConnectionStatusCard(")
            .substringBefore("private fun WirelessModeBadge(")

        assertFalse("ConnectionStatusCard 不得再内联 SettingSection", statusCardBody.contains("SettingSection("))
        assertFalse("ConnectionStatusCard 不得再内联 Switch", statusCardBody.contains("Switch("))
        assertTrue("ConnectionStatusCard 必须提供打开设置抽屉的入口", statusCardBody.contains("onOpenSettings"))
        assertTrue("ConnectionStatusCard 在无线模式下应显示紧凑徽标", statusCardBody.contains("WirelessModeBadge()"))
    }

    @Test
    fun `LaunchSettingsDrawer houses all six settings and WifiAdbSetupCard`() {
        val drawerBody = screenSrc
            .substringAfter("private fun LaunchSettingsDrawerBody(")
            .substringBefore("private fun HowToConnect(")

        assertTrue("抽屉必须包含无线连接开关", drawerBody.contains("R.string.dev_mode_title"))
        assertTrue("抽屉必须在无线开关下方条件展示 WifiAdbSetupCard", drawerBody.contains("WifiAdbSetupCard()"))
        assertTrue("抽屉必须包含音频镜像开关", drawerBody.contains("R.string.audio_mirror_title"))
        assertTrue("抽屉必须包含显示缩放 DPI 设置", drawerBody.contains("R.string.startup_dpi_title"))
        assertTrue("抽屉必须包含码率设置", drawerBody.contains("R.string.video_bitrate_title"))
        assertTrue("抽屉必须包含帧率设置", drawerBody.contains("R.string.video_fps_title"))
        assertTrue("抽屉必须包含键盘兼容模式开关", drawerBody.contains("R.string.vd_area_tier_title"))

        assertTrue(
            "窄屏应使用 ModalBottomSheet 承载设置",
            screenSrc.contains("ModalBottomSheet("),
        )
    }

    @Test
    fun `wide LaunchSettingsDrawer isolates focus inside Dialog with focusable button scrim`() {
        val drawerContainer = screenSrc
            .substringAfter("internal fun LaunchSettingsDrawer(")
            .substringBefore("private fun LaunchSettingsDrawerBody(")

        assertTrue("宽屏抽屉必须使用 Compose Dialog 窗口隔离焦点", drawerContainer.contains("Dialog("))
        assertTrue("宽屏 Dialog 必须关闭平台默认宽度限制", drawerContainer.contains("usePlatformDefaultWidth = false"))
        assertTrue(
            "宽屏 Dialog 必须配置 decorFitsSystemWindows = false",
            drawerContainer.contains("decorFitsSystemWindows = false"),
        )
        assertTrue("宽屏 Dialog 必须允许返回键关闭", drawerContainer.contains("dismissOnBackPress = true"))
        val primitivesSrc = sourceOf("app-server/src/main/java/com/dilinkauto/server/ui/AccessiblePrimitives.kt")
        val scrimBody = primitivesSrc
            .substringAfter("fun AccessibleModalScrim(")
            .substringBefore("fun KeyValueInfoRow(")
        assertTrue("宽屏遮罩必须复用共享的 AccessibleModalScrim", drawerContainer.contains("AccessibleModalScrim("))
        assertTrue("AccessibleModalScrim 必须暴露 Role.Button 语义", scrimBody.contains("role = Role.Button"))
        assertTrue(
            "AccessibleModalScrim 必须设置非空 contentDescription 供 TalkBack 播报",
            scrimBody.contains("this.contentDescription = contentDescription"),
        )
        assertTrue(
            "宽屏遮罩必须使用 launch_settings_close 作为关闭动作标签",
            drawerContainer.contains("R.string.launch_settings_close"),
        )
        assertFalse("宽屏遮罩不得再传 indication = null 抹掉焦点指示器", drawerContainer.contains("indication = null"))
    }

    @Test
    fun `SettingSection preset chip buttons meet 48dp minimum touch target height`() {
        assertFalse("预设按钮不得继续使用 30.dp 高度", settingsSrc.contains(".height(30.dp)"))
        assertFalse("ThemeModeSection 不得继续使用 34.dp 固定高度", settingsSrc.contains(".height(34.dp)"))
        assertTrue(
            "预设与主题按钮高度必须至少为 48.dp",
            settingsSrc.contains(".heightIn(min = 48.dp)") || settingsSrc.contains(".height(48.dp)"),
        )
        assertTrue(
            "SettingSection 与 ThemeModeSection 必须共用 SelectableRadioChipRow",
            Regex("""SelectableRadioChipRow\(""").findAll(settingsSrc).count() >= 2,
        )
    }

    @Test
    fun `ThemeModeSection buttons enforce 48dp minimum touch target and RadioButton semantics`() {
        val chipRowBlock = settingsSrc
            .substringAfter("internal fun <T> SelectableRadioChipRow(")
            .substringBefore("internal fun ThemeModeSection(")
        val themeBlock = settingsSrc
            .substringAfter("internal fun ThemeModeSection(")
            .substringBefore("internal fun settingInputContentDescription(")

        assertFalse("ThemeModeSection 不得再锁死 34.dp 高度", themeBlock.contains(".height(34.dp)"))
        assertTrue("ThemeModeSection 必须复用 SelectableRadioChipRow", themeBlock.contains("SelectableRadioChipRow("))
        assertTrue("SelectableRadioChipRow 必须挂接 selectableGroup()", chipRowBlock.contains(".selectableGroup()"))
        assertTrue(
            "SelectableRadioChipRow 按钮必须设置 48dp 最小触控尺寸",
            chipRowBlock.contains(".sizeIn(minWidth = 48.dp, minHeight = 48.dp)"),
        )
        assertTrue(
            "SelectableRadioChipRow 按钮必须声明 Role.RadioButton 与 selected 语义",
            chipRowBlock.contains("role = Role.RadioButton") && chipRowBlock.contains("selected = isSelected"),
        )
        assertTrue(
            "SelectableRadioChipRow 按钮应使用水平 12dp / 垂直 8dp 内边距",
            chipRowBlock.contains("PaddingValues(horizontal = 12.dp, vertical = 8.dp)"),
        )
    }

    @Test
    fun `CarLaunchScreen places InfoBar in top Column slot`() {
        val launchBody = screenSrc
            .substringAfter("fun CarLaunchScreen(")
            .substringBefore("internal fun BrandingSection(")

        assertTrue(
            "InfoBar 必须位于 BoxWithConstraints 之前的顶部流式槽位",
            launchBody.indexOf("InfoBar(infoChips)") in 0 until launchBody.indexOf("BoxWithConstraints("),
        )
        assertFalse(
            "不再允许将 InfoBar 作为 Alignment.TopCenter 悬浮遮罩",
            launchBody.contains("InfoBar(infoChips, modifier = Modifier.align(Alignment.TopCenter))"),
        )
    }

    @Test
    fun `user-facing strings remove internal hardware and virtual display jargon`() {
        val forbiddenEn = listOf(
            "VD composite area tier",
            "1.6x",
            "Snapdragon 439",
            "pending an on-vehicle check",
        )
        forbiddenEn.forEach { term ->
            assertFalse("values/strings.xml 不得再包含术语: $term", enStrings.contains(term, ignoreCase = true))
        }

        val forbiddenZh = listOf(
            "VD 合成面积档位",
            "1.6 倍",
            "1.6x",
            "骁龙 439",
            "推荐 439",
            "Snapdragon 439",
            "仍待实车验证",
            "pending an on-vehicle check",
        )
        listOf("values-zh-rCN/strings.xml" to zhCnStrings, "values-zh/strings.xml" to zhStrings).forEach { (name, content) ->
            forbiddenZh.forEach { term ->
                assertFalse("$name 不得再包含术语: $term", content.contains(term, ignoreCase = true))
            }
        }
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
