package com.dilinkauto.server.service

import com.dilinkauto.protocol.VdDeploy

/**
 * 车机端「校验 → 缺失/摘要不符时从内嵌资产暂存 → 再校验」的单点编排（issue #470）。
 *
 * 无 Shizuku 时手机无法自行把 `vd-server.jar` 放进 shell 私有目录（`/data/local/tmp/dilink-auto/`），
 * 由车机经 ADB shell stdin 暂存：内嵌摘要必须与握手下发的摘要一致才允许暂存（版本不一致直接
 * fail-closed），暂存命令在特权 shell 内完成 `sha256sum` 比对 + 原子 `mv` 并回显 [VdDeploy.STAGE_OK_MARKER]。
 *
 * 抽出为独立类以便单测用假实现覆盖各分支，不依赖 Android Resources。
 */
internal class VdJarStaging(
    private val embeddedJarProvider: () -> ByteArray?,
    private val executeAdb: (String) -> Boolean,
    private val executeAdbWithInput: (String, ByteArray) -> Boolean,
    private val logSink: (String, String) -> Unit,
) {
    private fun log(msg: String, level: String = "I") = logSink(msg, level)

    /**
     * 确保目标 JAR 存在且 SHA-256 与 [expectedSha256] 一致：
     * 1. 先在特权 shell 内校验；
     * 2. 失败则校验车机内嵌 JAR 摘要 == 期望摘要后，经 ADB stdin 原子暂存；
     * 3. 暂存成功后再校验一次（fail-closed 双保险，启动行内置守卫还会再验一次）。
     */
    fun ensureVerified(jarPath: String, expectedSha256: String): Boolean {
        val verifyCmd = VdDeploy.verifyJarSha256Command(expectedSha256, jarPath)
        if (executeAdb(verifyCmd)) return true
        log("VD server JAR missing or SHA-256 mismatch at $jarPath — staging embedded JAR via ADB", "I")
        return stageEmbeddedJar(jarPath, expectedSha256) && executeAdb(verifyCmd)
    }

    private fun stageEmbeddedJar(jarPath: String, expectedSha256: String): Boolean {
        val bytes = embeddedJarProvider()
        return if (bytes == null || bytes.isEmpty()) {
            log("Embedded ${VdDeploy.JAR_NAME} missing or unreadable — cannot stage VD server JAR (fail-closed)", "E")
            false
        } else {
            stageBytes(bytes, jarPath, expectedSha256)
        }
    }

    private fun stageBytes(bytes: ByteArray, jarPath: String, expectedSha256: String): Boolean {
        val embeddedSha = VdDeploy.sha256Hex(bytes)
        val stageCmd = VdDeploy.stageJarFromStdinCommand(expectedSha256, jarPath, exactBytes = bytes.size)
        return if (!embeddedJarMatches(embeddedSha, expectedSha256)) {
            log(
                "Embedded ${VdDeploy.JAR_NAME} SHA-256 mismatch " +
                    "(embedded=$embeddedSha expected=$expectedSha256) — refusing to stage (fail-closed)",
                "E",
            )
            false
        } else if (!executeAdbWithInput(stageCmd, bytes)) {
            log(
                "Staging ${VdDeploy.JAR_NAME} via ADB stdin failed " +
                    "(no ${VdDeploy.STAGE_OK_MARKER} marker) — aborting deploy (fail-closed)",
                "E",
            )
            false
        } else {
            log("Staged ${VdDeploy.JAR_NAME} (${bytes.size} bytes, sha256=$embeddedSha) to $jarPath", "I")
            true
        }
    }

    companion object {
        /** 车机内嵌 JAR 摘要是否与握手期望摘要一致（64 位十六进制，忽略大小写）。 */
        fun embeddedJarMatches(embeddedSha256: String, expectedSha256: String): Boolean =
            embeddedSha256.trim().equals(expectedSha256.trim(), ignoreCase = true)
    }
}
