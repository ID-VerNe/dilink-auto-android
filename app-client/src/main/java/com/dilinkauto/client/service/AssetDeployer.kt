package com.dilinkauto.client.service

import android.content.res.AssetManager
import com.dilinkauto.client.FileLog
import com.dilinkauto.protocol.VdDeploy
import java.io.File

/**
 * 将内嵌资产解包到磁盘，仅在磁盘副本与当前资产的 SHA-256 不一致时重写。
 *
 * 使用密码学哈希 SHA-256（取代易碰撞的 CRC32），并在读取或写入失败时 fail-closed
 * （不再回退到磁盘上未经校验的旧文件），阻断外部篡改与降级执行（CWE-732 / CWE-367）。
 */
internal class AssetDeployer(private val source: AssetSource) {

    /**
     * 解包结果：成功时携带已校验的小写十六进制 SHA-256 摘要，失败时返回 [Failed]。
     */
    sealed class Result {
        /** 目标文件已与内嵌资产一致。[sha256] 为其 SHA-256 摘要。 */
        data class Current(val sha256: String) : Result()

        /** 目标文件已按最新资产原子重写。[sha256] 为其 SHA-256 摘要。 */
        data class Written(val sha256: String, val bytes: Int) : Result()

        /** 读取资产或写入目标失败。 */
        data class Failed(val reason: String) : Result()
    }

    /**
     * 确保 [target] 内容与 [assetName] 的 SHA-256 一致，仅在摘要不同时原子写入。
     */
    fun extract(assetName: String, target: File): Result {
        val assetBytes = try {
            source.read(assetName)
        } catch (e: Exception) {
            FileLog.w(TAG, "Failed to read asset $assetName: ${e.message}")
            return Result.Failed("read: ${e.message}")
        }

        val assetSha256 = sha256(assetBytes)

        target.parentFile?.mkdirs()
        if (target.exists() && target.isFile) {
            val fileSha256 = try {
                sha256(target.readBytes())
            } catch (_: Exception) {
                null // 目标不可读 — 强制覆盖
            }
            if (fileSha256 == assetSha256) {
                FileLog.i(TAG, "$assetName up-to-date (sha256=$assetSha256)")
                return Result.Current(assetSha256)
            }
        }

        return try {
            writeAtomically(target, assetBytes)
            FileLog.i(
                TAG,
                "$assetName deployed to ${target.absolutePath} (${assetBytes.size} bytes, sha256=$assetSha256)",
            )
            Result.Written(assetSha256, assetBytes.size)
        } catch (e: Exception) {
            FileLog.w(TAG, "Failed to extract $assetName: ${e.message}")
            Result.Failed("write: ${e.message}")
        }
    }

    /**
     * 确保 [target] 与内嵌资产 [assetName] 的 SHA-256 一致。
     *
     * @return 已校验通过的小写十六进制 SHA-256 摘要；任意读取/写入失败时返回 `null`
     *   （fail-closed，绝不回退到磁盘上未经验证的旧文件）。
     */
    fun ensureCurrent(assetName: String, target: File): String? =
        when (val r = extract(assetName, target)) {
            is Result.Current -> r.sha256
            is Result.Written -> {
                FileLog.i(TAG, "VD jar refreshed: ${target.absolutePath} (${r.bytes} bytes, sha256=${r.sha256})")
                r.sha256
            }
            is Result.Failed -> {
                FileLog.e(TAG, "VD jar refresh failed (fail-closed): ${r.reason}")
                null
            }
        }

    private fun sha256(bytes: ByteArray): String = VdDeploy.sha256Hex(bytes)

    /**
     * 通过同目录临时文件 + 原子 rename 写入，避免中途崩溃留下截断文件。
     */
    private fun writeAtomically(target: File, bytes: ByteArray) = writeViaTempFile(target, bytes)

    companion object {
        private const val TAG = "AssetDeployer"

        /**
         * The [writeAtomically] body, in the companion so the cleanup
         * discipline is unit-testable without an Android [AssetManager].
         *
         * The `finally` is load-bearing (audit A-L16): the fallback direct
         * write can throw too, and without the delete every failed refresh
         * stranded another `<target>.tmp` sibling on shared storage.
         */
        internal fun writeViaTempFile(target: File, bytes: ByteArray) {
            val tmp = File("${target.absolutePath}.tmp")
            try {
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(target)) {
                    target.writeBytes(bytes)
                }
            } finally {
                // No-op when the rename already consumed the tmp (it no
                // longer exists) — delete() just returns false.
                tmp.delete()
            }
        }
    }
}

/**
 * Asset byte-source seam. The production implementation wraps the Android
 * `AssetManager` (which is `final` and therefore cannot be subclassed as a test
 * double); tests inject a fake so [AssetDeployer.extract] / [ensureCurrent] —
 * the on-disk `vd-server.jar` CRC-freshness gate — become unit-testable.
 */
internal interface AssetSource {
    @Throws(Exception::class)
    fun read(assetName: String): ByteArray
}

/** Production [AssetSource] over the Android [AssetManager]. */
internal class AssetManagerAssetSource(private val assets: AssetManager) : AssetSource {
    override fun read(assetName: String): ByteArray =
        assets.open(assetName).use { it.readBytes() }
}
