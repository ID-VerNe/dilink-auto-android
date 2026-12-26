package com.dilinkauto.client.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 手机端界面接入共享无障碍控件与输入框标签的源码级回归测试。
 *
 * [com.dilinkauto.ui.common.LabeledSwitchRow] 与 [com.dilinkauto.ui.common.LabeledRadioRow]
 * 本身的语义契约已收拢至 `:ui-common`；本测试专注于锁定手机端页面：
 *  1. AllowlistScreen、SettingsScreen、UpdateUi 不再出现裸 `Switch(` 或 `RadioButton(`；
 *  2. AllowlistScreen 的搜索框提供持久 `label` 而不只依赖会消失的 `placeholder`。
 */
class LabeledControlsContractTest {

    private val allowlistSrc =
        sourceOf("app-client/src/main/java/com/dilinkauto/client/AllowlistScreen.kt")
    private val settingsSrc =
        sourceOf("app-client/src/main/java/com/dilinkauto/client/ui/SettingsScreen.kt")
    private val updateUiSrc =
        sourceOf("app-client/src/main/java/com/dilinkauto/client/ui/UpdateUi.kt")

    @Test
    fun `AllowlistScreen uses LabeledSwitchRow and persistent search label`() {
        assertTrue(allowlistSrc.contains("LabeledSwitchRow("))
        assertFalse("AllowlistScreen 不得保留未合并的裸 Switch", allowlistSrc.contains("Switch("))
        val textFieldBlock = allowlistSrc.substringAfter("OutlinedTextField(").substringBefore("Spacer(")
        assertTrue(
            "AllowlistScreen 搜索输入框必须提供持久 label",
            textFieldBlock.contains("label = {"),
        )
    }

    @Test
    fun `SettingsScreen uses LabeledSwitchRow and LabeledRadioRow inside selectableGroup`() {
        assertTrue(settingsSrc.contains("LabeledSwitchRow("))
        assertTrue(settingsSrc.contains("LabeledRadioRow("))
        assertTrue(settingsSrc.contains(".selectableGroup()"))
        assertFalse("SettingsScreen 不得保留未合并的裸 Switch", settingsSrc.contains("Switch("))
        assertFalse("SettingsScreen 不得保留未合并的裸 RadioButton", settingsSrc.contains("RadioButton("))
    }

    @Test
    fun `UpdateUi uses LabeledSwitchRow for both update preference switches`() {
        assertTrue(
            "UpdateUi 必须使用两处 LabeledSwitchRow",
            Regex("""LabeledSwitchRow\(""").findAll(updateUiSrc).count() == 2,
        )
        assertFalse("UpdateUi 不得保留未合并的裸 Switch", updateUiSrc.contains("Switch("))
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
