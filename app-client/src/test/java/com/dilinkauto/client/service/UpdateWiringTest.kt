package com.dilinkauto.client.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 源码级钉子（issue #396）：把自更新评审 OBS-1~4 的接线固定住。
 *
 * 纯逻辑（恢复判定 / 状态迁移）由 [UpdatePendingPolicyTest] / [UpdateStateMachineTest]
 * 覆盖；这里只钉「副作用代码有没有真的调这些判定」，防止以后被改回旧行为。
 */
class UpdateWiringTest {

    private val manager = sourceOf("app-client/src/main/java/com/dilinkauto/client/service/UpdateManager.kt")
    private val installer = sourceOf("app-client/src/main/java/com/dilinkauto/client/service/ApkInstaller.kt")
    private val ui = sourceOf("app-client/src/main/java/com/dilinkauto/client/ui/UpdateUi.kt")

    @Test
    fun `OBS-1 init restores verified pending apk instead of deleting it unconditionally`() {
        val init = manager.substringAfter("fun init(context: Context)").substringBefore("private fun restorePendingPackage")
        assertTrue("init() 必须走 restorePendingPackage 判定后再决定删不删包", init.contains("restorePendingPackage("))
        assertFalse(
            "init() 不得再无条件删除 update.apk（OBS-1 的原缺陷）",
            init.contains("try { File(app.filesDir, APK_NAME).delete() } catch (_: Exception) {}"),
        )
        assertTrue("下载校验通过后必须落盘待安装元数据", manager.contains("persistPendingMeta("))
        assertTrue("安装成功清理更新包时必须同步清元数据", manager.contains("clearPendingMeta("))
    }

    @Test
    fun `OBS-1 restore compares the pending version against the installed app version`() {
        // 系统安装器成功 → 重启后已装版本 == 待安装版本，必须按无效残留清理而不是恢复横幅
        assertTrue(
            "UpdateManager 必须把当前已安装版本 BuildConfig.VERSION_NAME 传给 UpdatePendingPolicy.restore",
            Regex("""UpdatePendingPolicy\.restore\([\s\S]*actualSha,\s*BuildConfig\.VERSION_NAME""")
                .containsMatchIn(manager),
        )
        val state = sourceOf("app-client/src/main/java/com/dilinkauto/client/service/UpdateState.kt")
        assertTrue(
            "恢复判定必须拒绝「已装版本 >= 待安装版本」",
            state.contains("compareVersions(installedVersion, meta.version) >= 0"),
        )
    }

    @Test
    fun `OBS-2 install failure keeps version and retry dispatches to install instead of re-download`() {
        assertTrue(
            "installUpdate() 必须接受 Error(REINSTALL) 直接重试安装",
            manager.contains("UpdateStateMachine.startRetryInstall(it)"),
        )
        assertTrue(
            "Error 的「重试」必须按 retry 类型分流（REINSTALL 走 installUpdate）",
            ui.contains("UpdateRetry.REINSTALL -> UpdateManager.installUpdate()"),
        )
        assertTrue(
            "检查/下载失败的 Error 仍走重新检查",
            ui.contains("UpdateRetry.RECHECK -> UpdateManager.checkForUpdate(force = true)"),
        )
    }

    @Test
    fun `OBS-3 system installer checks unknown-sources permission and guides to settings`() {
        assertTrue("拉起系统安装器前必须查 canRequestPackageInstalls()", installer.contains("canRequestPackageInstalls()"))
        assertTrue(
            "未授权时必须跳转 ACTION_MANAGE_UNKNOWN_APP_SOURCES 授权页",
            installer.contains("Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES"),
        )
        assertTrue(
            "未授权分支必须与成功拉起区分（UnknownSourcesSettingsOpened）",
            installer.contains("SystemInstallResult.UnknownSourcesSettingsOpened"),
        )
        assertTrue(
            "未授权时状态给出可操作文案（update_unknown_sources_required）",
            manager.contains("R.string.update_unknown_sources_required"),
        )
    }

    @Test
    fun `OBS-4 check failure also records the cooldown timestamp`() {
        val check = manager.substringAfter("fun checkForUpdate(").substringBefore("private fun failCheck")
        val attempts = Regex("recordCheckAttempt\\(p\\)").findAll(check).count()
        assertTrue(
            "checkForUpdate 的成功/失败/版本为空分支都要记录检查时间戳，现有 $attempts 处（应为 4）",
            attempts >= 4,
        )
        assertTrue(
            "后台自动检查失败必须标记 silentOnMain = !force，避免污染主界面横幅",
            check.contains("silentOnMain = !force"),
        )
    }

    @Test
    fun `MainUpdateBanner renders Error and PermissionRequired with shared retry and dismiss wiring`() {
        val banner = ui.substringAfter("fun MainUpdateBanner").substringBefore("fun AboutUpdateSection")
        val about = ui.substringAfter("fun AboutUpdateSection")

        assertTrue(
            "MainUpdateBanner 必须处理 PermissionRequired 状态",
            banner.contains("is UpdateState.PermissionRequired ->"),
        )
        assertTrue("MainUpdateBanner 必须处理 Error 状态", banner.contains("is UpdateState.Error ->"))
        assertTrue("MainUpdateBanner 必须对 silentOnMain 后台失败保持静默", banner.contains("if (s.silentOnMain) return"))
        assertTrue("MainUpdateBanner 必须复用共享重试分发函数", banner.contains("dispatchUpdateRetry(s.retry)"))
        assertTrue("MainUpdateBanner 必须提供忽略错误入口", banner.contains("UpdateManager.dismissError()"))
        assertTrue(
            "MainUpdateBanner 权限引导卡必须提供打开系统设置入口",
            banner.contains("UpdateManager.openUnknownSourcesPermissionSettings()"),
        )
        assertTrue("AboutUpdateSection 必须复用共享重试分发函数", about.contains("dispatchUpdateRetry(s.retry)"))
        assertFalse("AboutUpdateSection 不得静默吞掉后台检查失败", about.contains("silentOnMain"))
    }

    @Test
    fun `MainActivity onResume triggers UpdateManager onAppResumed for unknown-sources auto-resume`() {
        val activity = sourceOf("app-client/src/main/java/com/dilinkauto/client/MainActivity.kt")
        val onResume = activity.substringAfter("override fun onResume()").substringBefore("override fun onNewIntent")
        val resumeIdx = onResume.indexOf("UpdateManager.onAppResumed()")
        val checkIdx = onResume.indexOf("UpdateManager.checkForUpdate(force = false)")
        assertTrue("MainActivity.onResume 必须调用 UpdateManager.onAppResumed()", resumeIdx >= 0)
        assertTrue("onAppResumed() 必须在自动检查前执行", resumeIdx < checkIdx)

        val onAppResumed = manager
            .substringAfter("fun onAppResumed()")
            .substringBefore("internal fun setStateForTest")
        assertTrue(
            "onAppResumed() 必须检查 canRequestPackageInstalls()",
            onAppResumed.contains("canRequestPackageInstalls()"),
        )
        assertTrue(
            "onAppResumed() 必须经 shouldAutoResumeInstall 判定后再调用 installUpdate()",
            onAppResumed.contains("UpdateStateMachine.shouldAutoResumeInstall") &&
                onAppResumed.contains("installUpdate()"),
        )
    }

    @Test
    fun `values-zh unknown sources string uses Simplified Chinese matching values-zh-rCN`() {
        val zh = sourceOf("app-client/src/main/res/values-zh/strings.xml")
        val zhCn = sourceOf("app-client/src/main/res/values-zh-rCN/strings.xml")
        val lineRegex = Regex("""<string name="update_unknown_sources_required">([^<]+)</string>""")
        val zhVal = lineRegex.find(zh)?.groupValues?.get(1)
        val zhCnVal = lineRegex.find(zhCn)?.groupValues?.get(1)
        assertTrue(
            "values-zh 与 values-zh-rCN 都必须包含 update_unknown_sources_required",
            zhVal != null && zhCnVal != null,
        )
        assertTrue(
            "values-zh 必须使用简体中文并与 values-zh-rCN 一致，实际：$zhVal vs $zhCnVal",
            zhVal == zhCnVal,
        )
    }

    @Test
    fun `startup restore runs on IO scope and guards sha256Hex with canRestoreMetadata`() {
        val init = manager.substringAfter("fun init(context: Context)").substringBefore("private fun restorePendingPackage")
        assertTrue("init() 必须把启动恢复派发到 scope.launch", init.contains("restoreJob = scope.launch"))
        val launchIndex = init.indexOf("scope.launch")
        val restoreCallIndex = init.indexOf("restorePendingPackage(")
        assertTrue(
            "restorePendingPackage 必须在 scope.launch 内部执行，避免阻塞主线程",
            launchIndex in 0 until restoreCallIndex,
        )

        val restoreFn = manager
            .substringAfter("private fun restorePendingPackage(")
            .substringBefore("private fun persistPendingMeta")
        val preCheckIndex = restoreFn.indexOf("UpdatePendingPolicy.canRestoreMetadata(")
        val hashIndex = restoreFn.indexOf("sha256Hex(apk)")
        assertTrue(
            "restorePendingPackage 必须在调用 sha256Hex(apk) 前先经过 UpdatePendingPolicy.canRestoreMetadata 预校验",
            preCheckIndex in 0 until hashIndex,
        )

        val check = manager.substringAfter("fun checkForUpdate(").substringBefore("private fun failCheck")
        val checkLaunchIndex = check.indexOf("scope.launch")
        val joinIndex = check.indexOf("restoreJob?.join()")
        val autoCheckIndex = check.indexOf("UpdatePolicy.autoCheckAllowed(")
        val startCheckIndex = check.indexOf("UpdateStateMachine.startCheck(")
        assertTrue("checkForUpdate 必须在 scope.launch 中等待 restoreJob?.join()", checkLaunchIndex in 0 until joinIndex)
        assertTrue("checkForUpdate 必须在 autoCheckAllowed 前等待 restoreJob?.join()", joinIndex in 0 until autoCheckIndex)
        assertTrue("checkForUpdate 必须在 startCheck 前等待 restoreJob?.join()", joinIndex in 0 until startCheckIndex)
    }

    /** Gradle 测试工作目录不保证是仓库根，向上找到含源文件的目录。 */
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
