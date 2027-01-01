package com.dilinkauto.protocol

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * 已配对（TOFU 固定指纹）的对端设备记录。
 */
data class PairedDevice(
    val fingerprintSha256: String,
    val deviceName: String,
    val pairedAtMs: Long,
)

/**
 * 对端证书指纹白名单存储接口（支持查询、持久化新增与立即撤销）。
 */
interface PeerTrustStore {
    fun isTrusted(fingerprintSha256: String): Boolean
    fun listTrusted(): List<PairedDevice>
    fun trust(device: PairedDevice)
    fun revoke(fingerprintSha256: String): Boolean
    fun find(fingerprintSha256: String): PairedDevice?
}

/**
 * 内存版信任存储，供单测与临时会话使用。
 */
class InMemoryTrustedPeerStore(initial: List<PairedDevice> = emptyList()) : PeerTrustStore {
    private val lock = Any()
    private val devices = LinkedHashMap<String, PairedDevice>()

    init {
        initial.forEach { trust(it) }
    }

    override fun isTrusted(fingerprintSha256: String): Boolean = find(fingerprintSha256) != null

    override fun listTrusted(): List<PairedDevice> = synchronized(lock) {
        devices.values.sortedByDescending { it.pairedAtMs }
    }

    override fun trust(device: PairedDevice) {
        val fp = requireNotNull(TlsIdentity.normalizeFingerprint(device.fingerprintSha256)) {
            "Invalid SHA-256 fingerprint"
        }
        val cleanName = device.deviceName.trim().ifEmpty { TlsIdentity.formatShortFingerprint(fp) }
        synchronized(lock) {
            devices[fp] = device.copy(fingerprintSha256 = fp, deviceName = cleanName)
        }
    }

    override fun revoke(fingerprintSha256: String): Boolean {
        val fp = TlsIdentity.normalizeFingerprint(fingerprintSha256) ?: return false
        return synchronized(lock) { devices.remove(fp) != null }
    }

    override fun find(fingerprintSha256: String): PairedDevice? {
        val fp = TlsIdentity.normalizeFingerprint(fingerprintSha256) ?: return null
        val targetBytes = fp.toByteArray(Charsets.US_ASCII)
        return synchronized(lock) {
            devices.entries.firstOrNull { (key, _) ->
                MessageDigest.isEqual(key.toByteArray(Charsets.US_ASCII), targetBytes)
            }?.value
        }
    }
}

/**
 * 基于私有 JSON 文件的对端指纹白名单持久化存储。
 *
 * 读取异常时 fail-closed 返回空集合，绝不放行未验证对端；写入采用临时文件 + owner-only 权限 + 原子替换。
 */
class FileTrustedPeerStore(private val file: File) : PeerTrustStore {
    private val lock = Any()
    private val gson = Gson()
    private val devices = LinkedHashMap<String, PairedDevice>()
    private var loaded = false

    override fun isTrusted(fingerprintSha256: String): Boolean = find(fingerprintSha256) != null

    override fun listTrusted(): List<PairedDevice> = synchronized(lock) {
        ensureLoadedLocked()
        devices.values.sortedByDescending { it.pairedAtMs }
    }

    override fun trust(device: PairedDevice) {
        val fp = requireNotNull(TlsIdentity.normalizeFingerprint(device.fingerprintSha256)) {
            "Invalid SHA-256 fingerprint"
        }
        val cleanName = device.deviceName.trim().ifEmpty { TlsIdentity.formatShortFingerprint(fp) }
        synchronized(lock) {
            ensureLoadedLocked()
            devices[fp] = device.copy(fingerprintSha256 = fp, deviceName = cleanName)
            persistLocked()
        }
    }

    override fun revoke(fingerprintSha256: String): Boolean {
        val fp = TlsIdentity.normalizeFingerprint(fingerprintSha256) ?: return false
        return synchronized(lock) {
            ensureLoadedLocked()
            val removed = devices.remove(fp) != null
            if (removed) persistLocked()
            removed
        }
    }

    override fun find(fingerprintSha256: String): PairedDevice? {
        val fp = TlsIdentity.normalizeFingerprint(fingerprintSha256) ?: return null
        val targetBytes = fp.toByteArray(Charsets.US_ASCII)
        return synchronized(lock) {
            ensureLoadedLocked()
            devices.entries.firstOrNull { (key, _) ->
                MessageDigest.isEqual(key.toByteArray(Charsets.US_ASCII), targetBytes)
            }?.value
        }
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        if (file.isFile) {
            loadFromDiskLocked()
        }
    }

    private fun loadFromDiskLocked() {
        try {
            val root = JsonParser.parseString(file.readText(Charsets.UTF_8))
            if (root.isJsonArray) {
                root.asJsonArray.mapNotNull(::parsePairedDevice).forEach { devices[it.fingerprintSha256] = it }
            }
        } catch (e: IOException) {
            PlatformLog.w(TAG, "Failed to read trusted peer store (fail-closed): ${e.javaClass.simpleName}")
            devices.clear()
        } catch (e: JsonParseException) {
            PlatformLog.w(TAG, "Corrupt trusted peer store JSON (fail-closed): ${e.javaClass.simpleName}")
            devices.clear()
        } catch (e: IllegalStateException) {
            PlatformLog.w(TAG, "Malformed trusted peer store structure (fail-closed): ${e.javaClass.simpleName}")
            devices.clear()
        }
    }

    private fun parsePairedDevice(elem: JsonElement): PairedDevice? {
        val obj = elem.takeIf { it.isJsonObject }?.asJsonObject
        val fp = TlsIdentity.normalizeFingerprint(obj?.get("fingerprintSha256")?.asString)
        return if (obj != null && fp != null) {
            val name = obj.get("deviceName")?.asString?.trim().orEmpty()
                .ifEmpty { TlsIdentity.formatShortFingerprint(fp) }
            val pairedAt = obj.get("pairedAtMs")?.asLong ?: 0L
            PairedDevice(fp, name, pairedAt)
        } else {
            null
        }
    }

    private fun persistLocked() {
        val parent = file.parentFile
        if (parent != null) {
            FileTlsIdentityStore.ensurePrivateDirectory(parent)
        }
        val tmp = File(file.parentFile ?: File("."), "${file.name}.tmp")
        val json = gson.toJson(devices.values.toList())
        tmp.writeText(json, Charsets.UTF_8)
        FileTlsIdentityStore.enforceOwnerOnlyFile(tmp)
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
        FileTlsIdentityStore.enforceOwnerOnlyFile(file)
    }

    companion object {
        private const val TAG = "FileTrustedPeerStore"
    }
}
