package com.dilinkauto.client

import com.dilinkauto.client.service.ShizukuWaitRetry
import com.dilinkauto.client.service.runShizukuDeployLoop
import com.dilinkauto.client.service.shizukuFailureStep
import com.dilinkauto.protocol.VdDeployOutcome
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * issue #537 第三代：Shizuku SDK 静态缓存 `permissionGranted` 在 binder 死亡后仍为 true 时，
 * 部署链路必须靠真实 binder 存活探针识别未就绪并退避等待，而不是拆会话。
 */
class ShizukuManagerBinderLivenessTest {

    private lateinit var originalPermissionProvider: () -> Boolean
    private lateinit var originalBinderAliveProvider: () -> Boolean

    @Before
    fun setUp() {
        originalPermissionProvider = ShizukuManager.permissionStatusProvider
        originalBinderAliveProvider = ShizukuManager.binderAliveProvider
    }

    @After
    fun tearDown() {
        ShizukuManager.permissionStatusProvider = originalPermissionProvider
        ShizukuManager.binderAliveProvider = originalBinderAliveProvider
        ShizukuManager.isDeployReady()
    }

    @Test
    fun `cached permission true with dead binder is not deploy ready and keeps status unavailable`() {
        // 复现 Shizuku 13.x 缓存 bug：binder 已死，checkSelfPermission() 仍恒返回 GRANTED。
        ShizukuManager.permissionStatusProvider = { true }
        ShizukuManager.binderAliveProvider = { false }

        assertTrue("缓存权限标志仍为 true（模拟 SDK bug）", ShizukuManager.checkPermission())
        assertTrue("前置状态确实被缓存权限刷成 true", ShizukuManager.isAvailable)
        assertFalse("binder 已死时 isBinderAlive() 必须为 false", ShizukuManager.isBinderAlive())
        assertFalse("binder 死 + 权限缓存 true 时 isDeployReady() 必须为 false", ShizukuManager.isDeployReady())
        assertFalse("isAvailable 不得再被缓存权限刷回 true", ShizukuManager.isAvailable)
        assertFalse(ShizukuManager.status.value.isAvailable)
    }

    @Test
    fun `permission revoked with binder alive is also not deploy ready`() {
        ShizukuManager.permissionStatusProvider = { false }
        ShizukuManager.binderAliveProvider = { true }

        assertTrue(ShizukuManager.isBinderAlive())
        assertFalse(ShizukuManager.isDeployReady())
        assertFalse(ShizukuManager.isAvailable)
    }

    @Test
    fun `binder probe throwing exception is treated as unavailable`() {
        ShizukuManager.permissionStatusProvider = { true }
        ShizukuManager.binderAliveProvider = { throw IllegalStateException("binder 探针异常") }

        assertFalse(ShizukuManager.isBinderAlive())
        assertFalse(ShizukuManager.isDeployReady())
        assertFalse(ShizukuManager.isAvailable)
    }

    @Test
    fun `30s outage with cached permission true backs off and recovers without session teardown`() = runBlocking {
        var nowMs = 0L
        var binderAlive = false
        ShizukuManager.permissionStatusProvider = { true }
        ShizukuManager.binderAliveProvider = { binderAlive }

        val sleeps = mutableListOf<Long>()
        val waitLogs = mutableListOf<Triple<Long, Int, Long>>()
        val retry = ShizukuWaitRetry(
            clockMs = { nowMs },
            sleep = { delayMs ->
                sleeps += delayMs
                nowMs += delayMs
                if (nowMs >= 30_000L) binderAlive = true
            },
            onWait = { waitMs, waitNo, waitedMs -> waitLogs += Triple(waitMs, waitNo, waitedMs) },
        )

        var deployCalls = 0
        var launchedCount = 0
        var cleanupCalls = 0
        var sessionNumber = 1

        val result = runShizukuDeployLoop(
            retry = retry,
            isDeployReady = { ShizukuManager.isDeployReady() },
            deploy = {
                deployCalls++
                VdDeployOutcome(forcedKill = false, launched = true, sessionToken = "session-token")
            },
            onDeployFailure = { _, _ ->
                val step = shizukuFailureStep(ShizukuManager.isBinderAlive() && ShizukuManager.checkPermission())
                if (step == ShizukuWaitRetry.Step.FAIL_CLOSED) {
                    cleanupCalls++
                    sessionNumber++
                }
                step
            },
            onLaunched = { launchedCount++ },
        )

        assertEquals(
            ShizukuWaitRetry.Result.Succeeded(attempts = 6, waitedMs = 30_000L, waitCount = 5),
            result,
        )
        assertEquals("退避序列 1/2/4/8/15s，恰在 30s 恢复", listOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L), sleeps)
        assertEquals(listOf(1, 2, 3, 4, 5), waitLogs.map { it.second })
        assertEquals("binder 未恢复前不得调用 deploy", 1, deployCalls)
        assertEquals(1, launchedCount)
        assertEquals("30.3s 停机预算内必须零 cleanupSession()", 0, cleanupCalls)
        assertEquals("整段会话不重建，仍是 session #1", 1, sessionNumber)
        assertTrue(ShizukuManager.isAvailable)
    }

    @Test
    fun `deploy failure after binder dies mid-attempt waits instead of failing closed`() = runBlocking {
        var nowMs = 0L
        var binderAlive = true
        ShizukuManager.permissionStatusProvider = { true }
        ShizukuManager.binderAliveProvider = { binderAlive }
        val sleeps = mutableListOf<Long>()
        val retry = ShizukuWaitRetry(
            clockMs = { nowMs },
            sleep = { delayMs ->
                sleeps += delayMs
                nowMs += delayMs
                binderAlive = true
            },
        )

        var deployCalls = 0
        var cleanupCalls = 0
        val result = runShizukuDeployLoop(
            retry = retry,
            isDeployReady = { ShizukuManager.isDeployReady() },
            deploy = {
                deployCalls++
                if (deployCalls == 1) {
                    // 预探通过后 binder 才死：deploy 返回 null，失败重探必须走 isBinderAlive()。
                    binderAlive = false
                    null
                } else {
                    VdDeployOutcome(forcedKill = false, launched = true, sessionToken = "token")
                }
            },
            onDeployFailure = { _, _ ->
                val step = shizukuFailureStep(ShizukuManager.isBinderAlive() && ShizukuManager.checkPermission())
                if (step == ShizukuWaitRetry.Step.FAIL_CLOSED) cleanupCalls++
                step
            },
            onLaunched = {},
        )

        assertEquals(0, cleanupCalls)
        assertTrue(sleeps.isNotEmpty())
        assertEquals(listOf(1_000L), sleeps)
        assertEquals(2, deployCalls)
        assertEquals(ShizukuWaitRetry.Result.Succeeded(attempts = 2, waitedMs = 1_000L, waitCount = 1), result)
    }

    @Test
    fun `binder alive and permitted deploy failures remain deterministic fail-closed`() = runBlocking {
        ShizukuManager.permissionStatusProvider = { true }
        ShizukuManager.binderAliveProvider = { true }

        val outcomes = listOf<VdDeployOutcome?>(
            null,
            VdDeployOutcome(forcedKill = false, launched = false, sessionToken = ""),
        )
        for (failedOutcome in outcomes) {
            var nowMs = 0L
            val sleeps = mutableListOf<Long>()
            val retry = ShizukuWaitRetry(
                clockMs = { nowMs },
                sleep = { delayMs ->
                    sleeps += delayMs
                    nowMs += delayMs
                },
            )
            var cleanupCalls = 0
            var deployCalls = 0

            val result = runShizukuDeployLoop(
                retry = retry,
                isDeployReady = { ShizukuManager.isDeployReady() },
                deploy = {
                    deployCalls++
                    failedOutcome
                },
                onDeployFailure = { _, _ ->
                    val step = shizukuFailureStep(ShizukuManager.isBinderAlive() && ShizukuManager.checkPermission())
                    if (step == ShizukuWaitRetry.Step.FAIL_CLOSED) cleanupCalls++
                    step
                },
                onLaunched = { error("失败用例不得触发 onLaunched") },
            )

            assertEquals(
                ShizukuWaitRetry.Result.FailedClosed(attempts = 1, waitedMs = 0L, waitCount = 0),
                result,
            )
            assertEquals("确定性失败立即清理一次，不进入退避", 1, cleanupCalls)
            assertEquals(1, deployCalls)
            assertTrue(sleeps.isEmpty())
        }
    }
}
