package com.dilinkauto.ui.common

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 共享无障碍 UI 原语源码级契约测试（WCAG 2.2 SC 4.1.2 / 1.3.1 / 2.4.6 / 1.4.4）。
 *
 * 集中校验 `:ui-common` 内的 [LabeledSwitchRow]、[LabeledRadioRow]、[ScreenTitle]、
 * [SectionHeading] 与 [AdaptiveScrollColumn]，避免 `:app-client` 与 `:app-server` 重复断言。
 */
class LabeledControlsContractTest {

    private val labeledControlsSrc =
        sourceOf("ui-common/src/main/java/com/dilinkauto/ui/common/LabeledControls.kt")
    private val accessiblePrimitivesSrc =
        sourceOf("ui-common/src/main/java/com/dilinkauto/ui/common/AccessiblePrimitives.kt")

    @Test
    fun `LabeledSwitchRow merges row semantics with Role Switch and null Switch callback`() {
        assertTrue(labeledControlsSrc.contains(".toggleable("))
        assertTrue(labeledControlsSrc.contains("role = Role.Switch"))
        assertTrue(labeledControlsSrc.contains("onCheckedChange = null"))
    }

    @Test
    fun `LabeledRadioRow merges row semantics with Role RadioButton and null RadioButton callback`() {
        assertTrue(labeledControlsSrc.contains(".selectable("))
        assertTrue(labeledControlsSrc.contains("role = Role.RadioButton"))
        assertTrue(labeledControlsSrc.contains("onClick = null"))
    }

    @Test
    fun `ScreenTitle and SectionHeading declare heading semantics and AdaptiveScrollColumn pads after scroll`() {
        val headingMatches = Regex("""semantics \{ heading\(\) \}""").findAll(accessiblePrimitivesSrc).count()
        assertTrue("ScreenTitle 与 SectionHeading 均必须声明 heading() 语义", headingMatches == 2)
        val scrollIndex = accessiblePrimitivesSrc.indexOf(".verticalScroll(scrollState)")
        val paddingIndex = accessiblePrimitivesSrc.indexOf(".padding(contentPadding)")
        assertTrue("AdaptiveScrollColumn 必须启用 verticalScroll", scrollIndex >= 0)
        assertTrue("AdaptiveScrollColumn 的 contentPadding 必须挂在 verticalScroll 之后", paddingIndex > scrollIndex)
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
