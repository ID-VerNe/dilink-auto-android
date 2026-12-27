package com.dilinkauto.client.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 进程重启后「待安装更新包」恢复判定单测（issue #396 OBS-1）。
 *
 * 只有元数据齐全、包仍在且大小与 SHA-256 都对得上、且当前已安装版本仍低于待安装版本时
 * 才恢复 ReadyToInstall；任一不满足都判丢弃（由 `UpdateManager.init()` 删包清元数据回 Idle）。
 */
class UpdatePendingPolicyTest {

    private val sha = "a".repeat(64)
    private val meta = PendingUpdateMeta("20261225-2007", 1024L, sha)

    /** 尚未安装更新时的当前版本（低于 meta.version）。 */
    private val installedOld = "20261117-2247"

    @Test
    fun `restores ready to install when meta and apk match`() {
        assertEquals(
            UpdateState.ReadyToInstall("20261225-2007"),
            UpdatePendingPolicy.restore(meta, apkExists = true, apkSize = 1024L, apkSha256 = sha, installedVersion = installedOld),
        )
        // 摘要大小写不敏感
        assertEquals(
            UpdateState.ReadyToInstall("20261225-2007"),
            UpdatePendingPolicy.restore(meta, apkExists = true, apkSize = 1024L, apkSha256 = sha.uppercase(), installedVersion = installedOld),
        )
        // 老语义化版本（1.0.3）低于日期版本，仍可正常恢复
        assertEquals(
            UpdateState.ReadyToInstall("20261225-2007"),
            UpdatePendingPolicy.restore(meta, apkExists = true, apkSize = 1024L, apkSha256 = sha, installedVersion = "1.0.3"),
        )
    }

    @Test
    fun `discards when meta is missing or malformed`() {
        assertNull(UpdatePendingPolicy.restore(null, apkExists = true, apkSize = 1024L, apkSha256 = sha, installedVersion = installedOld))
        assertNull(UpdatePendingPolicy.restore(meta.copy(version = " "), true, 1024L, sha, installedOld))
        assertNull(UpdatePendingPolicy.restore(meta.copy(sizeBytes = 0L), true, 1024L, sha, installedOld))
        assertNull(UpdatePendingPolicy.restore(meta.copy(sha256 = "not-a-sha"), true, 1024L, sha, installedOld))
    }

    @Test
    fun `discards when apk is missing, truncated or has a different hash`() {
        assertNull(UpdatePendingPolicy.restore(meta, apkExists = false, apkSize = 1024L, apkSha256 = sha, installedVersion = installedOld))
        assertNull(UpdatePendingPolicy.restore(meta, apkExists = true, apkSize = 1023L, apkSha256 = sha, installedVersion = installedOld))
        assertNull(UpdatePendingPolicy.restore(meta, apkExists = true, apkSize = 1024L, apkSha256 = "b".repeat(64), installedVersion = installedOld))
        assertNull(UpdatePendingPolicy.restore(meta, apkExists = true, apkSize = 1024L, apkSha256 = null, installedVersion = installedOld))
    }

    @Test
    fun `discards when the installed version already reached the pending version`() {
        // 系统安装器拉起成功 → 覆盖安装 → 进程被替换重启：同版本/更新版本不得恢复 ReadyToInstall
        assertNull(
            UpdatePendingPolicy.restore(meta, apkExists = true, apkSize = 1024L, apkSha256 = sha, installedVersion = "20261225-2007"),
        )
        assertNull(
            UpdatePendingPolicy.restore(meta, apkExists = true, apkSize = 1024L, apkSha256 = sha, installedVersion = "20261226-0100"),
        )
        // 已装版本仍落后才恢复（OBS-1 的正常场景）
        assertEquals(
            UpdateState.ReadyToInstall("20261225-2007"),
            UpdatePendingPolicy.restore(meta, apkExists = true, apkSize = 1024L, apkSha256 = sha, installedVersion = installedOld),
        )
    }

    @Test
    fun `canRestoreMetadata accepts valid pending package before hashing`() {
        assertTrue(
            UpdatePendingPolicy.canRestoreMetadata(
                meta,
                apkExists = true,
                apkSize = 1024L,
                installedVersion = installedOld,
            ),
        )
        assertTrue(
            UpdatePendingPolicy.canRestoreMetadata(
                meta,
                apkExists = true,
                apkSize = 1024L,
                installedVersion = "1.0.3",
            ),
        )
        assertTrue(
            UpdatePendingPolicy.canRestoreMetadata(
                meta,
                apkExists = true,
                apkSize = 1024L,
                installedVersion = "",
            ),
        )
    }

    @Test
    fun `canRestoreMetadata rejects already installed versions, missing apks and size mismatches`() {
        // 已安装版本达到或超过待安装版本
        assertFalse(
            UpdatePendingPolicy.canRestoreMetadata(
                meta,
                apkExists = true,
                apkSize = 1024L,
                installedVersion = "20261225-2007",
            ),
        )
        assertFalse(
            UpdatePendingPolicy.canRestoreMetadata(
                meta,
                apkExists = true,
                apkSize = 1024L,
                installedVersion = "20261226-0100",
            ),
        )
        // APK 缺失或大小不一致
        assertFalse(
            UpdatePendingPolicy.canRestoreMetadata(
                meta,
                apkExists = false,
                apkSize = 1024L,
                installedVersion = installedOld,
            ),
        )
        assertFalse(
            UpdatePendingPolicy.canRestoreMetadata(
                meta,
                apkExists = true,
                apkSize = 1023L,
                installedVersion = installedOld,
            ),
        )
    }

    @Test
    fun `canRestoreMetadata rejects missing or malformed meta`() {
        assertFalse(
            UpdatePendingPolicy.canRestoreMetadata(
                null,
                apkExists = true,
                apkSize = 1024L,
                installedVersion = installedOld,
            ),
        )
        assertFalse(
            UpdatePendingPolicy.canRestoreMetadata(
                meta.copy(version = " "),
                apkExists = true,
                apkSize = 1024L,
                installedVersion = installedOld,
            ),
        )
        assertFalse(
            UpdatePendingPolicy.canRestoreMetadata(
                meta.copy(sizeBytes = 0L),
                apkExists = true,
                apkSize = 0L,
                installedVersion = installedOld,
            ),
        )
        assertFalse(
            UpdatePendingPolicy.canRestoreMetadata(
                meta.copy(sha256 = "not-a-sha"),
                apkExists = true,
                apkSize = 1024L,
                installedVersion = installedOld,
            ),
        )
    }
}
