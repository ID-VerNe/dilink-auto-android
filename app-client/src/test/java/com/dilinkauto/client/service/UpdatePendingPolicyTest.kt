package com.dilinkauto.client.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 进程重启后「待安装更新包」恢复判定单测（issue #396 OBS-1）。
 *
 * 只有元数据齐全、包仍在且大小与 SHA-256 都对得上才恢复 ReadyToInstall；
 * 任一不满足都判丢弃（由 `UpdateManager.init()` 删包清元数据回 Idle）。
 */
class UpdatePendingPolicyTest {

    private val sha = "a".repeat(64)
    private val meta = PendingUpdateMeta("20261225-2007", 1024L, sha)

    @Test
    fun `restores ready to install when meta and apk match`() {
        assertEquals(
            UpdateState.ReadyToInstall("20261225-2007"),
            UpdatePendingPolicy.restore(meta, apkExists = true, apkSize = 1024L, apkSha256 = sha)
        )
        // 摘要是 hex，大小写不敏感
        assertEquals(
            UpdateState.ReadyToInstall("20261225-2007"),
            UpdatePendingPolicy.restore(meta, apkExists = true, apkSize = 1024L, apkSha256 = sha.uppercase())
        )
    }

    @Test
    fun `discards when meta is missing or malformed`() {
        assertNull(UpdatePendingPolicy.restore(null, apkExists = true, apkSize = 1024L, apkSha256 = sha))
        assertNull(UpdatePendingPolicy.restore(meta.copy(version = " "), true, 1024L, sha))
        assertNull(UpdatePendingPolicy.restore(meta.copy(sizeBytes = 0L), true, 1024L, sha))
        assertNull(UpdatePendingPolicy.restore(meta.copy(sha256 = "not-a-sha"), true, 1024L, sha))
    }

    @Test
    fun `discards when apk is missing, truncated or has a different hash`() {
        assertNull(UpdatePendingPolicy.restore(meta, apkExists = false, apkSize = 1024L, apkSha256 = sha))
        assertNull(UpdatePendingPolicy.restore(meta, apkExists = true, apkSize = 1023L, apkSha256 = sha))
        assertNull(UpdatePendingPolicy.restore(meta, apkExists = true, apkSize = 1024L, apkSha256 = "b".repeat(64)))
        assertNull(UpdatePendingPolicy.restore(meta, apkExists = true, apkSize = 1024L, apkSha256 = null))
    }
}