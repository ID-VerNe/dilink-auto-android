package com.dilinkauto.client.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 源码级钉子（issue #538-b）：`cleanupSession` 的幂等闸门与 `stale session #0` 噪声。
 *
 * 现场（`client.log:36341-36345`、`:257`）：同一条 `cleanupSession: tearing down session #10`
 * 连打两次（第二次走 `empty session — skip physical display restore`），中间夹
 * `cleanupSession: stale session #0 (active #10) — skipping`；另见 `stale session #0 (active #7)`。
 *
 * 根因与墓碑：
 *  1. 监听循环 `finally` 无条件 `cleanupSession(sessionId)`：未 accept 就被取消时传的是 0 哨兵，
 *     对上一代残留的活跃代际打出 `stale session #0 (active #N)` → 必须以 `sessionId != 0` 守卫；
 *  2. `stopEverything()` / `handleHandshake()` 重置收尾护栏，让同一代际可以二次收尾 →
 *     代际判定统一收口到 [SessionCleanupGate]（每代际至多一次），且不得再重置护栏。
 */
class ConnectionServiceCleanupWiringTest {

    private val source = sourceOf("app-client/src/main/java/com/dilinkauto/client/service/ConnectionService.kt")

    /** 从 `listenAndHandleOneConnection` 里的局部 `sessionId` 一直截到帧处理器之前（含 finally）。 */
    private fun listenLoopBlock(): String =
        source.substringAfter("var sessionId = 0").substringBefore("// ─── Frame Handlers ───")

    @Test
    fun `listen loop finally guards zero sentinel before cleanup`() {
        val finallyBlock = listenLoopBlock().substringAfter("} finally {")
        assertTrue("监听循环必须保留 finally 收尾", finallyBlock.contains("cleanupSession("))
        assertTrue(
            "issue #538-b：本轮没有 accept 到会话（sessionId 仍为 0 哨兵）时不得调用 cleanupSession，" +
                "否则会对残留的活跃代际打出 `stale session #0 (active #N) — skipping` 噪声",
            finallyBlock.contains("if (sessionId != 0) cleanupSession(sessionId)"),
        )
    }

    @Test
    fun `accept registers generation with gate instead of a raw guard`() {
        val block = listenLoopBlock()
        assertTrue(
            "accept 成功后必须把新代际登记进收尾闸门",
            block.contains("sessionCleanupGate.onSessionAccepted(sessionId)"),
        )
        assertFalse(
            "不得再有裸的 cleanupGuard 读写（代际状态统一收口到 SessionCleanupGate）",
            source.contains("cleanupGuard.compareAndSet") ||
                source.contains("cleanupGuard.set(") ||
                source.contains("private val cleanupGuard"),
        )
        assertFalse(
            "不得再直接给 activeSessionId 赋值（由闸门 onSessionAccepted / tryBeginCleanup 维护）",
            source.contains("activeSessionId ="),
        )
    }

    @Test
    fun `cleanupSession routes through gate decisions`() {
        val cleanupPath = source
            .substringAfter("private fun beginCleanup(")
            .substringBefore("private fun stopEverything()")
        assertTrue(
            "cleanupSession 必须持有 SessionCleanupGate 并逐个代际申请收尾权",
            source.contains("private val sessionCleanupGate = SessionCleanupGate()") &&
                cleanupPath.contains("sessionCleanupGate.tryBeginCleanup(sessionId)"),
        )
        for (decision in listOf(
            "CleanupDecision.NO_SESSION",
            "CleanupDecision.ALREADY_CLEANED",
            "CleanupDecision.STALE",
            "CleanupDecision.RUN",
        )) {
            assertTrue("cleanupSession 路径必须显式分派 $decision", cleanupPath.contains(decision))
        }
        assertTrue(
            "0 哨兵（无会话）必须静默返回，不打日志、不进入收尾",
            Regex("""CleanupDecision\.NO_SESSION\s*->\s*false""").containsMatchIn(cleanupPath),
        )
        assertTrue(
            "同代际幂等跳过日志必须可 grep（already cleaned up session #N）",
            cleanupPath.contains("already cleaned up session #\$sessionId"),
        )
        assertTrue(
            "真 stale 仍保留原 `stale session #N (active #M) — skipping` 日志口径",
            cleanupPath.contains("cleanupSession: stale session #\$sessionId ") &&
                cleanupPath.contains("(active #\${sessionCleanupGate.activeSessionId}) — skipping"),
        )
        assertTrue(
            "cleanupSession 必须由 beginCleanup 放行后才执行收尾体",
            cleanupPath.contains("if (!beginCleanup(sessionId)) return"),
        )
        val tearingDownAt = cleanupPath.indexOf("cleanupSession: tearing down session")
        val runBranchAt = cleanupPath.indexOf("CleanupDecision.RUN")
        assertTrue(
            "只有 RUN 分支（取得本代际收尾权）之后才允许打 tearing down 日志",
            runBranchAt in 0 until tearingDownAt,
        )
    }

    @Test
    fun `stopEverything and handleHandshake no longer re-arm teardown for the same generation`() {
        val stop = source
            .substringAfter("private fun stopEverything()")
            .substringBefore("// ─── System ───")
        assertTrue("stopEverything 仍必须调用 cleanupSession()", stop.contains("cleanupSession()"))
        assertFalse(
            "issue #538-b：stopEverything 不得重置护栏让同一代际二次收尾" +
                "（现场第二条 tearing down session #N + empty session 的来源）",
            stop.contains("resetCleanupGuard") || stop.contains("cleanupGuard.set(false)"),
        )
        val handshake = source
            .substringAfter("private fun handleHandshake(request: HandshakeRequest)")
            .substringBefore("private fun handleCarAutoUpdate(")
        assertFalse(
            "issue #538-b：handleHandshake 不得为同一代际重新上膛" +
                "（重握手竞态会把已收尾代际放行二次收尾）",
            handshake.contains("resetCleanupGuard") || handshake.contains("cleanupGuard.set(false)"),
        )
        assertFalse(
            "resetCleanupGuard 及其调用必须整体移除",
            source.contains("resetCleanupGuard("),
        )
    }

    @Test
    fun `teardownFailedHandshake guards through the gate`() {
        val teardown = source
            .substringAfter("internal fun teardownFailedHandshake(")
            .substringBefore("private fun realDisplaySize()")
        assertTrue(
            "握手失败拆除必须用 sessionCleanupGate.isActive 做代际守卫",
            teardown.contains("sessionCleanupGate.isActive(sessionId)"),
        )
        assertTrue(
            "已收尾代际的迟到失败必须按 wasCleaned 静默，不刷 stale 日志",
            teardown.contains("sessionCleanupGate.wasCleaned(sessionId)"),
        )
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
