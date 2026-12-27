package com.dilinkauto.client.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 自更新状态机、冷却与版本判定纯函数单测（issue #391）。
 */
class UpdateStateMachineTest {

    // ─── 状态迁移 ───

    @Test
    fun `startCheck allowed only from non-busy states`() {
        assertEquals(UpdateState.Checking, UpdateStateMachine.startCheck(UpdateState.Idle))
        assertEquals(UpdateState.Checking, UpdateStateMachine.startCheck(UpdateState.UpToDate("20261225-1924")))
        assertEquals(UpdateState.Checking, UpdateStateMachine.startCheck(UpdateState.Error("boom")))
        assertEquals(
            UpdateState.Checking,
            UpdateStateMachine.startCheck(UpdateState.Available("20261225-1924", 100L)),
        )

        assertNull(UpdateStateMachine.startCheck(UpdateState.Checking))
        assertNull(UpdateStateMachine.startCheck(UpdateState.Downloading(10, "v")))
        assertNull(UpdateStateMachine.startCheck(UpdateState.ReadyToInstall("v")))
        assertNull(UpdateStateMachine.startCheck(UpdateState.Installing("v")))
    }

    @Test
    fun `check outcomes only transition from checking`() {
        val available = UpdateStateMachine.checkFoundNewer(UpdateState.Checking, "20261225-1924", 123L, "notes")
        assertEquals(UpdateState.Available("20261225-1924", 123L, "notes"), available)
        assertEquals(
            UpdateState.UpToDate("20261117-2247"),
            UpdateStateMachine.checkUpToDate(UpdateState.Checking, "20261117-2247"),
        )
        assertEquals(
            UpdateState.Error("manifest invalid"),
            UpdateStateMachine.checkFailed(UpdateState.Checking, "manifest invalid"),
        )

        assertNull(UpdateStateMachine.checkFoundNewer(UpdateState.Idle, "v", 1L, ""))
        assertNull(UpdateStateMachine.checkUpToDate(UpdateState.Downloading(0, "v"), "v"))
        assertNull(UpdateStateMachine.checkFailed(UpdateState.ReadyToInstall("v"), "x"))
    }

    @Test
    fun `download lifecycle transitions are guarded by current state`() {
        val downloading = UpdateStateMachine.startDownload(UpdateState.Available("20261225-1924", 100L))
        assertEquals(UpdateState.Downloading(0, "20261225-1924"), downloading)
        assertNull(UpdateStateMachine.startDownload(UpdateState.Idle))
        assertNull(UpdateStateMachine.startDownload(UpdateState.Checking))
        assertNull(UpdateStateMachine.startDownload(UpdateState.Downloading(5, "v")))

        val current = UpdateState.Downloading(30, "20261225-1924")
        assertEquals(UpdateState.Downloading(55, "20261225-1924"), UpdateStateMachine.downloadProgress(current, 55))
        assertEquals(UpdateState.Downloading(0, "20261225-1924"), UpdateStateMachine.downloadProgress(current, -3))
        assertEquals(UpdateState.Downloading(100, "20261225-1924"), UpdateStateMachine.downloadProgress(current, 250))
        assertNull(UpdateStateMachine.downloadProgress(UpdateState.Available("v", 1L), 50))

        assertEquals(
            UpdateState.ReadyToInstall("20261225-1924"),
            UpdateStateMachine.downloadReady(current),
        )
        assertEquals(
            UpdateState.Error("sha mismatch", UpdateRetry.RECHECK),
            UpdateStateMachine.downloadFailed(current, "sha mismatch"),
        )
        assertNull(UpdateStateMachine.downloadReady(UpdateState.Checking))
        assertNull(UpdateStateMachine.downloadFailed(UpdateState.Idle, "x"))
    }

    @Test
    fun `install lifecycle transitions are guarded by current state`() {
        val ready = UpdateState.ReadyToInstall("20261225-1924")
        val installing = UpdateStateMachine.startInstall(ready)
        assertEquals(UpdateState.Installing("20261225-1924"), installing)
        assertNull(UpdateStateMachine.startInstall(UpdateState.Available("v", 1L)))
        assertNull(UpdateStateMachine.startInstall(UpdateState.Installing("v")))

        val current = UpdateState.Installing("20261225-1924")
        assertEquals(UpdateState.UpToDate("20261225-1924"), UpdateStateMachine.installFinished(current))
        assertEquals(UpdateState.ReadyToInstall("20261225-1924"), UpdateStateMachine.installReturnedToReady(current))
        // issue #396 OBS-2：安装失败保留版本号并默认走 REINSTALL（重试安装，不重下）。
        assertEquals(
            UpdateState.Error("err", UpdateRetry.REINSTALL, "20261225-1924"),
            UpdateStateMachine.installFailed(current, "err"),
        )
        assertEquals(
            UpdateState.Error("missing", UpdateRetry.RECHECK, "20261225-1924"),
            UpdateStateMachine.installFailed(current, "missing", UpdateRetry.RECHECK),
        )
        assertNull(UpdateStateMachine.installFinished(UpdateState.ReadyToInstall("v")))
        assertNull(UpdateStateMachine.installFailed(UpdateState.Downloading(0, "v"), "x"))
    }

    // ─── 安装失败重试（issue #396 OBS-2） ───

    @Test
    fun `install retry transitions only from reinstall error and keeps the version`() {
        val reinstall = UpdateState.Error("install failed", UpdateRetry.REINSTALL, "20261225-1924")
        assertEquals(UpdateState.Installing("20261225-1924"), UpdateStateMachine.startRetryInstall(reinstall))
        // 查/下载失败的 Error 没有可安装的本地包，不能直接进 Installing
        assertNull(UpdateStateMachine.startRetryInstall(UpdateState.Error("check failed")))
        // REINSTALL 但丢了版本号也不行
        assertNull(UpdateStateMachine.startRetryInstall(UpdateState.Error("install failed", UpdateRetry.REINSTALL)))
        assertNull(UpdateStateMachine.startRetryInstall(UpdateState.Error("x", UpdateRetry.REINSTALL, " ")))
        assertNull(UpdateStateMachine.startRetryInstall(UpdateState.ReadyToInstall("v")))
        assertNull(UpdateStateMachine.startRetryInstall(UpdateState.Idle))
    }

    @Test
    fun `startCheck is blocked by an install failure awaiting retry`() {
        // 待安装包还在时，回到前台触发的自动检查不能把状态冲掉（否则会删包重下）
        assertNull(
            UpdateStateMachine.startCheck(UpdateState.Error("install failed", UpdateRetry.REINSTALL, "v")),
        )
        assertNull(
            UpdateStateMachine.startCheck(UpdateState.PermissionRequired("v", "allow unknown sources")),
        )
        // 检查/下载失败的 Error 仍允许自动重查
        assertEquals(
            UpdateState.Checking,
            UpdateStateMachine.startCheck(UpdateState.Error("check failed", UpdateRetry.RECHECK)),
        )
    }

    @Test
    fun `checkFailed tags background check failures as silent on main screen`() {
        assertEquals(
            UpdateState.Error("offline", UpdateRetry.RECHECK, silentOnMain = true),
            UpdateStateMachine.checkFailed(UpdateState.Checking, "offline", silentOnMain = true),
        )
        assertEquals(
            UpdateState.Error("offline", UpdateRetry.RECHECK, silentOnMain = false),
            UpdateStateMachine.checkFailed(UpdateState.Checking, "offline", silentOnMain = false),
        )
    }

    @Test
    fun `permission required transitions from installing and supports retry and auto resume`() {
        val installing = UpdateState.Installing("20261225-1924")
        val permission = UpdateStateMachine.installNeedsPermission(installing, "allow unknown apps")
        assertEquals(UpdateState.PermissionRequired("20261225-1924", "allow unknown apps"), permission)
        assertNull(UpdateStateMachine.installNeedsPermission(UpdateState.ReadyToInstall("v"), "msg"))

        // PermissionRequired 可直接重试安装，不重新下载
        assertEquals(
            UpdateState.Installing("20261225-1924"),
            UpdateStateMachine.startRetryInstall(permission!!),
        )
        assertNull(UpdateStateMachine.startRetryInstall(UpdateState.PermissionRequired(" ", "msg")))

        // 仅在已授权时自动续装，未授权返回不循环
        assertTrue(UpdateStateMachine.shouldAutoResumeInstall(permission, canRequestPackageInstalls = true))
        assertFalse(UpdateStateMachine.shouldAutoResumeInstall(permission, canRequestPackageInstalls = false))
        assertFalse(UpdateStateMachine.shouldAutoResumeInstall(UpdateState.Idle, canRequestPackageInstalls = true))
        assertFalse(
            UpdateStateMachine.shouldAutoResumeInstall(
                UpdateState.Error("err", UpdateRetry.REINSTALL, "v"),
                canRequestPackageInstalls = true,
            ),
        )
    }

    @Test
    fun `dismissError clears recheck to idle and restores reinstall or permission to ready when apk exists`() {
        val recheck = UpdateState.Error("network", UpdateRetry.RECHECK)
        assertEquals(UpdateState.Idle, UpdateStateMachine.dismissError(recheck, hasVerifiedApk = true))
        assertEquals(UpdateState.Idle, UpdateStateMachine.dismissError(recheck, hasVerifiedApk = false))

        val reinstall = UpdateState.Error("installer failed", UpdateRetry.REINSTALL, "20261225-1924")
        assertEquals(
            UpdateState.ReadyToInstall("20261225-1924"),
            UpdateStateMachine.dismissError(reinstall, hasVerifiedApk = true),
        )
        assertEquals(UpdateState.Idle, UpdateStateMachine.dismissError(reinstall, hasVerifiedApk = false))
        assertEquals(
            UpdateState.Idle,
            UpdateStateMachine.dismissError(
                UpdateState.Error("installer failed", UpdateRetry.REINSTALL, null),
                hasVerifiedApk = true,
            ),
        )

        val permission = UpdateState.PermissionRequired("20261225-1924", "allow")
        assertEquals(
            UpdateState.ReadyToInstall("20261225-1924"),
            UpdateStateMachine.dismissError(permission, hasVerifiedApk = true),
        )
        assertEquals(UpdateState.Idle, UpdateStateMachine.dismissError(permission, hasVerifiedApk = false))

        assertNull(UpdateStateMachine.dismissError(UpdateState.Idle, hasVerifiedApk = true))
        assertNull(UpdateStateMachine.dismissError(UpdateState.ReadyToInstall("v"), hasVerifiedApk = true))
        assertNull(UpdateStateMachine.dismissError(UpdateState.Downloading(50, "v"), hasVerifiedApk = true))
    }

    // ─── 版本判定 ───

    @Test
    fun `checkDisposition treats newer timestamp as update and equal or older as up to date`() {
        assertEquals(
            CheckDisposition.NEWER,
            UpdatePolicy.checkDisposition("20261225-1924", "20261117-2247"),
        )
        assertEquals(
            CheckDisposition.UP_TO_DATE,
            UpdatePolicy.checkDisposition("20261225-1924", "20261225-1924"),
        )
        assertEquals(
            CheckDisposition.UP_TO_DATE,
            UpdatePolicy.checkDisposition("20261225-1923", "20261225-1924"),
        )
        // 历史语义化版本装机的老用户也能被日期版本识别为有更新
        assertEquals(
            CheckDisposition.NEWER,
            UpdatePolicy.checkDisposition("20261225-1924", "1.0.3"),
        )
    }

    // ─── 6h 冷却 ───

    @Test
    fun `autoCheckAllowed respects switch, cooldown boundary and clock rollback`() {
        val hour = 60 * 60 * 1000L
        val last = 1_000_000L
        assertFalse(UpdatePolicy.autoCheckAllowed(false, 0L, last))
        assertTrue(UpdatePolicy.autoCheckAllowed(true, 0L, last))
        assertFalse(UpdatePolicy.autoCheckAllowed(true, last, last + 6 * hour - 1))
        assertTrue(UpdatePolicy.autoCheckAllowed(true, last, last + 6 * hour))
        assertTrue(UpdatePolicy.autoCheckAllowed(true, last, last + 7 * hour))
        // 时钟回拨：不应把用户永久锁在冷却里
        assertTrue(UpdatePolicy.autoCheckAllowed(true, last, last - hour))
        // 自定义冷却
        assertFalse(UpdatePolicy.autoCheckAllowed(true, last, last + 500, cooldownMs = 1000))
        assertTrue(UpdatePolicy.autoCheckAllowed(true, last, last + 1000, cooldownMs = 1000))
    }

    // ─── 下载进度 ───

    @Test
    fun `progressPercent handles normal, clamped and unknown totals`() {
        assertEquals(0, UpdatePolicy.progressPercent(0, 100))
        assertEquals(50, UpdatePolicy.progressPercent(50, 100))
        assertEquals(100, UpdatePolicy.progressPercent(100, 100))
        assertEquals(100, UpdatePolicy.progressPercent(150, 100))
        assertEquals(0, UpdatePolicy.progressPercent(10, 0))
        assertEquals(0, UpdatePolicy.progressPercent(10, -1))
        assertEquals(33, UpdatePolicy.progressPercent(1, 3))
    }
}
