package com.dilinkauto.client.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 手机端共享 UI 原语无障碍语义回归钉子（WCAG 2.2 SC 4.1.2 / SC 1.3.1）。
 *
 * 覆盖 SettingsScreen（空闲超时入口、3 项单选弹窗、SetupItem 权限状态）与
 * PhoneScreenMask 的无障碍角色、分组及状态描述契约。
 */
class ClientAccessibilityContractTest {

    private val settingsSrc = sourceOf("app-client/src/main/java/com/dilinkauto/client/ui/SettingsScreen.kt")
    private val labeledControlsSrc = sourceOf("app-client/src/main/java/com/dilinkauto/client/ui/LabeledControls.kt")
    private val maskSrc = sourceOf("app-client/src/main/java/com/dilinkauto/client/ui/PhoneScreenMask.kt")

    @Test
    fun settingsScreenAssignsRolesSelectableGroupAndStateDescriptionWithoutCheckmarks() {
        assertTrue(
            "空闲超时设置行必须声明 Role.Button",
            settingsSrc.contains(".clickable(role = Role.Button) { showIdleTimeoutDialog = true }"),
        )
        assertTrue(
            "空闲超时弹窗 3 个选项必须包裹在 selectableGroup() 内",
            settingsSrc.contains(".selectableGroup()"),
        )
        assertTrue(
            "空闲超时弹窗必须复用 LabeledRadioRow，由共享控件提供 selectable + Role.RadioButton + RadioButton(onClick = null)",
            settingsSrc.contains("LabeledRadioRow(") &&
                labeledControlsSrc.contains(".selectable(") &&
                labeledControlsSrc.contains("role = Role.RadioButton") &&
                labeledControlsSrc.contains("onClick = null"),
        )
        assertTrue(
            "SetupItem 必须通过 stateDescription 暴露已授权状态并声明 Role.Button",
            settingsSrc.contains("stateDescription: String? = null") &&
                settingsSrc.contains("this.stateDescription = stateDescription") &&
                settingsSrc.contains("role = Role.Button"),
        )
        assertFalse(
            "SetupItem 不得再用 Unicode 对勾符号 ✓ 拼接标题传达权限状态",
            settingsSrc.contains("✓"),
        )
    }

    @Test
    fun phoneScreenMaskAssignsButtonRole() {
        assertTrue(
            "PhoneScreenMask 语义块必须声明 role = Role.Button",
            maskSrc.contains("role = Role.Button"),
        )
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
