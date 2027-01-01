package com.dilinkauto.client.ui

import com.dilinkauto.protocol.testing.RepoSourceLoader
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 手机端无障碍控件与输入框标签的源码级回归测试。
 *
 * app-client 单测运行在纯 JVM（无 Compose UI 测试运行时），沿用仓库既有的
 * sourceOf 契约测试范式，锁定：
 *  1. [LabeledSwitchRow] 与 [LabeledRadioRow] 通过 `Modifier.toggleable` / `Modifier.selectable`
 *     合并整行语义，并分别给内部控件传 `onCheckedChange = null` / `onClick = null`；
 *  2. AllowlistScreen、SettingsScreen、UpdateUi 不再出现裸 `Switch(` 或 `RadioButton(`；
 *  3. AllowlistScreen 的搜索框提供持久 `label` 而不只依赖会消失的 `placeholder`。
 */
class LabeledControlsContractTest {

    private val labeledControlsSrc =
        RepoSourceLoader.readText("app-client/src/main/java/com/dilinkauto/client/ui/LabeledControls.kt")
    private val allowlistSrc =
        RepoSourceLoader.readText("app-client/src/main/java/com/dilinkauto/client/AllowlistScreen.kt")
    private val settingsSrc =
        RepoSourceLoader.readText("app-client/src/main/java/com/dilinkauto/client/ui/SettingsScreen.kt")
    private val updateUiSrc =
        RepoSourceLoader.readText("app-client/src/main/java/com/dilinkauto/client/ui/UpdateUi.kt")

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
}
