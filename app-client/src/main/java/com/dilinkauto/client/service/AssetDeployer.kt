package com.dilinkauto.client.service

import android.content.res.AssetManager
import com.dilinkauto.client.FileLog
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * 将内嵌资产解包到磁盘，仅在磁盘副本与当前资产的 SHA-256 不一致时重写。
 *
 * 使用密码学哈希 SHA-256（取代易碰撞的 CRC32），全程通过固定大小缓冲区流式计算与写入
 * （避免把完整 APK 资产与磁盘副本同时加载进堆内存），并缓存进程内不可变的 APK 资产摘要；
 * 读取或写入失败时 fail-closed（不再回退到磁盘上未经校验的旧文件），阻断外部篡改与降级执行（CWE-732 / CWE-367）。
 */
internal class AssetDeployer(private val source: AssetSource) {

    /** 进程内不可变 APK 资产摘要缓存：重复握手/旋转校验直接复用，无需再次读 APK。 */
    private val assetDigestCache = ConcurrentHashMap<String, String>()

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
     * 确保 [target] 内容与 [assetName] 的 SHA-256 一致，仅在摘要不同时原子流式写入。
     */
    @Suppress("ReturnCount")
    fun extract(assetName: String, target: File): Result {
        val assetSha256 = try {
            resolveAssetSha256(assetName)
        } catch (e: Exception) {
            FileLog.w(TAG, "Failed to read asset $assetName: ${e.message}")
            return Result.Failed("read: ${e.message}")
        }

        target.parentFile?.mkdirs()
        if (target.exists() && target.isFile) {
            val fileSha256 = try {
                FileInputStream(target).use { sha256Stream(it) }
            } catch (_: Exception) {
                null // 目标不可读 — 强制覆盖
            }
            if (fileSha256 == assetSha256) {
                FileLog.i(TAG, "$assetName up-to-date (sha256=$assetSha256)")
                return Result.Current(assetSha256)
            }
        }

        return try {
            val bytesWritten = writeStreamViaTempFile(target) { source.open(assetName) }
            FileLog.i(
                TAG,
                "$assetName deployed to ${target.absolutePath} ($bytesWritten bytes, sha256=$assetSha256)",
            )
            Result.Written(assetSha256, bytesWritten)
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

    private fun resolveAssetSha256(assetName: String): String {
        assetDigestCache[assetName]?.let { return it }
        val digest = source.open(assetName).use { sha256Stream(it) }
        assetDigestCache[assetName] = digest
        return digest
    }

    companion object {
        private const val TAG = "AssetDeployer"
        private const val STREAM_BUFFER_BYTES = 64 * 1024
        private val HEX_CHARS = "0123456789abcdef".toCharArray()
        private const val HEX_MASK = 0x0F
        private const val BYTE_MASK = 0xFF
        private const val HIGH_NIBBLE_SHIFT = 4

        internal fun sha256Stream(input: InputStream): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(STREAM_BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) digest.update(buffer, 0, read)
            }
            val raw = digest.digest()
            val out = CharArray(raw.size * 2)
            for (i in raw.indices) {
                val v = raw[i].toInt() and BYTE_MASK
                out[i * 2] = HEX_CHARS[v ushr HIGH_NIBBLE_SHIFT]
                out[i * 2 + 1] = HEX_CHARS[v and HEX_MASK]
            }
            return String(out)
        }

        /**
         * 通过同目录临时文件流式写入 + 原子 rename，避免中途崩溃留下截断文件或双倍堆分配。
         */
        internal fun writeStreamViaTempFile(target: File, openStream: () -> InputStream): Int {
            val tmp = File("${target.absolutePath}.tmp")
            try {
                val written = copyToFile(openStream, tmp)
                if (!tmp.renameTo(target)) {
                    return copyToFile(openStream, target)
                }
                return written
            } finally {
                // No-op when the rename already consumed the tmp (it no
                // longer exists) — delete() just returns false.
                tmp.delete()
            }
        }

        private fun copyToFile(openStream: () -> InputStream, destination: File): Int {
            val total = openStream().use { input ->
                FileOutputStream(destination).use { output ->
                    copyStream(input, output).also { output.flush() }
                }
            }
            return total.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }

        private fun copyStream(input: InputStream, output: FileOutputStream): Long {
            var total = 0L
            val buffer = ByteArray(STREAM_BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) {
                    output.write(buffer, 0, read)
                    total += read
                }
            }
            return total
        }

        /**
         * The [writeAtomically] body, in the companion so the cleanup
         * discipline is unit-testable without an Android [AssetManager].
         *
         * The `finally` is load-bearing (audit A-L16): the fallback direct
         * write can throw too, and without the delete every failed refresh
         * stranded another `<target>.tmp` sibling on shared storage.
         */
        internal fun writeViaTempFile(target: File, bytes: ByteArray) {
            writeStreamViaTempFile(target) { ByteArrayInputStream(bytes) }
        }
    }
}

/**
 * Asset stream-source seam. The production implementation wraps the Android
 * `AssetManager` (which is `final` and therefore cannot be subclassed as a test
 * double); tests inject a fake so [AssetDeployer.extract] / [ensureCurrent]
 * become unit-testable.
 */
internal interface AssetSource {
    @Throws(Exception::class)
    fun open(assetName: String): InputStream = ByteArrayInputStream(read(assetName))

    @Throws(Exception::class)
    fun read(assetName: String): ByteArray = throw UnsupportedOperationException("Implement open() or read()")
}

/** Production [AssetSource] over the Android [AssetManager]. */
internal class AssetManagerAssetSource(private val assets: AssetManager) : AssetSource {
    override fun open(assetName: String): InputStream = assets.open(assetName)
}
