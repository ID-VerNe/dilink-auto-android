package com.dilinkauto.client.service

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.security.MessageDigest

/** 清单里的单个 Release 资产描述。 */
data class UpdateAsset(
    val name: String,
    val size: Long,
    val sha256: String,
    val url: String,
)

/**
 * GitHub Release `update.json` 清单（由 scripts/generate_update_manifest.py 生成，issue #390）。
 *
 * 手机端固定从 `/releases/latest/download/update.json` 拉取，不经过 GitHub API，
 * 避免匿名请求 60 次/小时的限流。
 */
data class UpdateManifest(
    val version: String,
    val tag: String,
    val htmlUrl: String,
    val notes: String,
    val phoneApk: UpdateAsset,
    val carApk: UpdateAsset? = null,
) {
    companion object {
        const val ENDPOINT =
            "https://github.com/ID-VerNe/dilink-auto-android/releases/latest/download/update.json"

        internal const val REPO_DOWNLOAD_PREFIX =
            "https://github.com/ID-VerNe/dilink-auto-android/releases/download/"

        private val DATE_VERSION = Regex("""^\d{8}-\d{4}$""")
        private val SHA256_HEX = Regex("""^[0-9a-fA-F]{64}$""")

        /**
         * 解析并严格校验清单；任何字段缺失/不合法/来源不符都返回 null（调用方报
         * `update_invalid_manifest` 并放弃本次更新，不会进入下载）。
         */
        fun parse(json: String): UpdateManifest? {
            return try {
                val root = JsonParser.parseString(json)
                if (!root.isJsonObject) return null
                val obj = root.asJsonObject
                val schemaElement = obj.get("schema") ?: return null
                if (!schemaElement.isJsonPrimitive || !schemaElement.asJsonPrimitive.isNumber) return null
                if (schemaElement.asInt != 1) return null
                val version = obj.stringOrNull("version") ?: return null
                if (!DATE_VERSION.matches(version)) return null
                val tag = obj.stringOrNull("tag") ?: return null
                if (tag != "v$version") return null
                val phone = parseAsset(obj.objectOrNull("phone_apk")) ?: return null
                if (!isValidAsset(phone)) return null
                val car = obj.objectOrNull("car_apk")?.let { parseAsset(it) }
                if (car != null && !isValidAsset(car)) return null
                UpdateManifest(
                    version = version,
                    tag = tag,
                    htmlUrl = obj.stringOrNull("html_url") ?: "",
                    notes = obj.stringOrNull("notes") ?: "",
                    phoneApk = phone.copy(sha256 = phone.sha256.lowercase()),
                    carApk = car?.copy(sha256 = car.sha256.lowercase()),
                )
            } catch (_: Exception) {
                null
            }
        }

        internal fun isValidAsset(asset: UpdateAsset): Boolean =
            asset.name.endsWith(".apk") &&
                asset.size > 0L &&
                SHA256_HEX.matches(asset.sha256) &&
                asset.url.startsWith(REPO_DOWNLOAD_PREFIX)

        private fun JsonObject.stringOrNull(key: String): String? {
            val element = get(key) ?: return null
            if (!element.isJsonPrimitive || !element.asJsonPrimitive.isString) return null
            return element.asString.takeIf { it.isNotEmpty() }
        }

        private fun JsonObject.objectOrNull(key: String): JsonObject? {
            val element = get(key) ?: return null
            return if (element.isJsonObject) element.asJsonObject else null
        }

        private fun parseAsset(obj: JsonObject?): UpdateAsset? {
            obj ?: return null
            val name = obj.stringOrNull("name") ?: return null
            val sizeElement = obj.get("size") ?: return null
            if (!sizeElement.isJsonPrimitive || !sizeElement.asJsonPrimitive.isNumber) return null
            val size = sizeElement.asLong
            val sha256 = obj.stringOrNull("sha256") ?: return null
            val url = obj.stringOrNull("url") ?: return null
            return UpdateAsset(name = name, size = size, sha256 = sha256, url = url)
        }
    }
}

/** 计算文件 SHA-256（小写 hex），流式读取，不把整包读进内存。 */
internal fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().toHex()
}

/** 校验文件 SHA-256（忽略大小写；定长比较）。 */
internal fun verifySha256(file: File, expectedHex: String): Boolean {
    val actual = sha256Hex(file).lowercase()
    val expected = expectedHex.trim().lowercase()
    return MessageDigest.isEqual(
        actual.toByteArray(Charsets.US_ASCII),
        expected.toByteArray(Charsets.US_ASCII)
    )
}

/**
 * 判断两组 APK 签名证书是否一致（逐证书算 SHA-256 后比较集合，顺序无关）。
 * 任一组为空返回 false，避免空集合 == 空集合被误判为「签名一致」。
 */
internal fun signerDigestsMatch(current: List<ByteArray>, candidate: List<ByteArray>): Boolean {
    if (current.isEmpty() || candidate.isEmpty()) return false
    val currentSet = current.map { sha256Bytes(it) }.toSet()
    val candidateSet = candidate.map { sha256Bytes(it) }.toSet()
    return currentSet == candidateSet
}

private fun sha256Bytes(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

private fun ByteArray.toHex(): String {
    val chars = CharArray(size * 2)
    for (i in indices) {
        val v = this[i].toInt() and 0xFF
        chars[i * 2] = HEX_CHARS[v ushr 4]
        chars[i * 2 + 1] = HEX_CHARS[v and 0x0F]
    }
    return String(chars)
}

private const val HEX_CHARS = "0123456789abcdef"
