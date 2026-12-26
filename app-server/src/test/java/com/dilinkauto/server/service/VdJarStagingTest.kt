package com.dilinkauto.server.service

import com.dilinkauto.protocol.VdDeploy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * issue #470：车机端 [VdJarStaging] 的「校验 → 内嵌暂存 → 再校验」分支覆盖。
 *
 * 用假实现替代 ADB 与 assets，不依赖 Android 运行时。
 */
class VdJarStagingTest {

    private val embeddedBytes = ByteArray(128) { (it * 7 % 251).toByte() }
    private val embeddedSha = VdDeploy.sha256Hex(embeddedBytes)
    private val otherSha = "0".repeat(64)

    private class Recorder {
        val logs = mutableListOf<Pair<String, String>>()
        val adbCommands = mutableListOf<String>()
        val inputCalls = mutableListOf<Pair<String, ByteArray>>()
        var verifyResults = ArrayDeque(listOf(false, true))
        var stageResult = true

        fun executeAdb(cmd: String): Boolean {
            adbCommands += cmd
            return if (verifyResults.isEmpty()) false else verifyResults.removeFirst()
        }

        fun executeAdbWithInput(cmd: String, data: ByteArray): Boolean {
            inputCalls += cmd to data
            return stageResult
        }
    }

    private fun staging(recorder: Recorder, embedded: ByteArray? = embeddedBytes): VdJarStaging =
        VdJarStaging(
            embeddedJarProvider = { embedded },
            executeAdb = recorder::executeAdb,
            executeAdbWithInput = recorder::executeAdbWithInput,
            logSink = { msg, level -> recorder.logs += level to msg },
        )

    @Test
    fun `already verified jar skips staging entirely`() {
        val rec = Recorder()
        rec.verifyResults = ArrayDeque(listOf(true))
        val ok = staging(rec).ensureVerified(VdDeploy.JAR_PATH, embeddedSha)
        assertTrue(ok)
        assertEquals("首次校验通过后不得再执行命令", 1, rec.adbCommands.size)
        assertTrue("不得调用 stdin 暂存", rec.inputCalls.isEmpty())
    }

    @Test
    fun `verify failure stages embedded jar with exact bytes then re-verifies`() {
        val rec = Recorder()
        val ok = staging(rec).ensureVerified(VdDeploy.JAR_PATH, embeddedSha)
        assertTrue("校验失败 → 内嵌暂存 → 再校验通过 必须返回 true", ok)

        assertEquals("必须先 verify 失败一次、暂存后再 verify 一次", 2, rec.adbCommands.size)
        assertTrue(rec.adbCommands[0].contains(VdDeploy.VERIFY_OK_MARKER))
        assertTrue(rec.adbCommands[1].contains(VdDeploy.VERIFY_OK_MARKER))

        assertEquals("必须调用一次 stdin 暂存", 1, rec.inputCalls.size)
        val (cmd, data) = rec.inputCalls.single()
        assertTrue("暂存命令必须是带精确字节数的 head -c 版本: $cmd", cmd.contains("head -c ${embeddedBytes.size} > \"\$tmp\""))
        assertTrue("暂存命令必须校验期望摘要: $cmd", cmd.contains("'$embeddedSha'"))
        assertTrue("暂存命令必须输出 STAGE_OK 标记: $cmd", cmd.contains(VdDeploy.STAGE_OK_MARKER))
        assertTrue("传给传输层的字节必须与内嵌 JAR 完全一致", embeddedBytes.contentEquals(data))
        assertTrue("日志必须记录暂存成功", rec.logs.any { it.first == "I" && it.second.contains("Staged") })
    }

    @Test
    fun `embedded jar sha mismatch fails closed without staging`() {
        val rec = Recorder()
        rec.verifyResults = ArrayDeque(listOf(false, false))
        val ok = staging(rec).ensureVerified(VdDeploy.JAR_PATH, otherSha)
        assertFalse("内嵌摘要与握手摘要不一致必须 fail-closed", ok)
        assertTrue("摘要不一致时不得调用 stdin 暂存", rec.inputCalls.isEmpty())
        assertTrue(
            "必须记录两侧摘要便于排查",
            rec.logs.any { it.second.contains("SHA-256 mismatch") && it.second.contains(otherSha) },
        )
    }

    @Test
    fun `missing embedded jar fails closed without staging`() {
        val rec = Recorder()
        rec.verifyResults = ArrayDeque(listOf(false, false))
        assertFalse(
            "内嵌 JAR 缺失必须 fail-closed",
            staging(rec, embedded = null).ensureVerified(VdDeploy.JAR_PATH, embeddedSha),
        )
        assertFalse(
            "空内嵌 JAR 必须 fail-closed",
            staging(rec, embedded = ByteArray(0)).ensureVerified(VdDeploy.JAR_PATH, embeddedSha),
        )
        assertTrue(rec.inputCalls.isEmpty())
        assertTrue(rec.logs.any { it.first == "E" && it.second.contains("missing or unreadable") })
    }

    @Test
    fun `staging without STAGE_OK marker fails closed and does not re-verify`() {
        val rec = Recorder()
        rec.stageResult = false
        rec.verifyResults = ArrayDeque(listOf(false, true))
        val ok = staging(rec).ensureVerified(VdDeploy.JAR_PATH, embeddedSha)
        assertFalse("暂存未返回 STAGE_OK 必须 fail-closed", ok)
        assertEquals("暂存失败后不得继续 re-verify", 1, rec.adbCommands.size)
        assertTrue(rec.logs.any { it.first == "E" && it.second.contains(VdDeploy.STAGE_OK_MARKER) })
    }

    @Test
    fun `re-verify failure after staging fails closed`() {
        val rec = Recorder()
        rec.verifyResults = ArrayDeque(listOf(false, false))
        val ok = staging(rec).ensureVerified(VdDeploy.JAR_PATH, embeddedSha)
        assertFalse("暂存后再校验仍失败必须 fail-closed", ok)
        assertEquals(2, rec.adbCommands.size)
    }

    @Test
    fun `embeddedJarMatches ignores hex case and whitespace`() {
        assertTrue(VdJarStaging.embeddedJarMatches(embeddedSha.uppercase(), embeddedSha))
        assertTrue(VdJarStaging.embeddedJarMatches(" $embeddedSha ", embeddedSha))
        assertFalse(VdJarStaging.embeddedJarMatches(embeddedSha, otherSha))
    }
}
