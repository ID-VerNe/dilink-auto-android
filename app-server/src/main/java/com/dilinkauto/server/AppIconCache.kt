package com.dilinkauto.server

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.dilinkauto.protocol.ProtocolDecodeException
import com.dilinkauto.protocol.requirePackageName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * 车机端纯内存图标缓存 —— 在后台一次性解码缩放后，供桌面网格 O(1) 渲染。
 *
 * 手机端在下发 `APP_LIST` 时携带高分辨率源 PNG（192x192）。
 * [putSource] 仅将原始 PNG 字节暂存在内存中，不写 eMMC；
 * [prepareAll] 在 `Dispatchers.IO` 上以受限并发（4）批量解码缩放并写入 [prepared]，
 * 完成后立即清空 [sourceCache] 释放原始 PNG 字节内存。
 * 渲染侧通过 [getPrepared] 进行 O(1) 查询，断连 [clear] 与卸载 [evict] 均为纯内存操作，零磁盘 I/O。
 */
class AppIconCache internal constructor(
    private val decodeIcon: (pngBytes: ByteArray, sizePx: Int) -> ImageBitmap?,
) {
    constructor() : this(::decodeAndScaleIcon)

    /**
     * 兼容既有传入 cacheDir 的调用方（如单元测试）。
     * 缓存仅驻留内存，不再创建目录或读写磁盘。
     */
    constructor(@Suppress("UNUSED_PARAMETER") cacheDir: File) : this(::decodeAndScaleIcon)

    private val sourceCache = ConcurrentHashMap<String, ByteArray>()

    // 网格尺寸的已解码位图缓存，仅由 [prepareAll] 写入，按 packageName 索引。
    private val prepared = ConcurrentHashMap<String, ImageBitmap>()

    /** 每次 [prepareAll] 成功准备新图标或 [clear] 后自增，供 Compose UI 观察并触发重组。 */
    @Volatile var preparedVersion: Int = 0
        private set

    /** 将手机端下发的源 PNG 字节暂存到内存缓存中（不落盘）。 */
    fun putSource(packageName: String, pngBytes: ByteArray) {
        if (pngBytes.isEmpty()) return
        // 保留协议层包名校验（CWE-22 防护纵深）：拒绝路径遍历/非法包名进入缓存。
        try {
            requirePackageName(packageName)
        } catch (_: ProtocolDecodeException) {
            return
        }
        sourceCache[packageName] = pngBytes
    }

    /**
     * 同步 O(1) 查询 —— 返回可直接渲染的 [ImageBitmap]，未准备好则返回 null。
     * 仅在 [prepareAll] 完成后可命中。
     */
    fun getPrepared(packageName: String): ImageBitmap? = prepared[packageName]

    /** 当前已准备好的网格图标数量。 */
    fun preparedCount(): Int = prepared.size

    /** 当前内存 [sourceCache] 中尚未释放的原始 PNG 条目数（仅供单测验证）。 */
    internal fun sourceCount(): Int = sourceCache.size

    /**
     * 在 `Dispatchers.IO` 上以受限并发（4）批量解码并缩放图标到网格尺寸。
     * 完成后立即释放 [sourceCache] 中的原始 PNG 字节数组以降低车机内存占用。
     *
     * @param apps 应用列表
     * @param sizePx 目标图标像素尺寸（如 64dp 对应像素值）
     * @return 本次成功准备的图标数量
     */
    suspend fun prepareAll(apps: List<com.dilinkauto.protocol.AppInfo>, sizePx: Int): Int = withContext(Dispatchers.IO) {
        val sem = Semaphore(4) // 8 核 A53，限制并发度为 4 以控制 native 堆峰值
        val results = coroutineScope {
            apps.map { app ->
                async {
                    sem.withPermit { prepareOne(app.packageName, sizePx) }
                }
            }.awaitAll()
        }
        // 解码完成后清空源 PNG 字节缓存，避免原始 PNG 与已解码 Bitmap 双份驻留内存
        sourceCache.clear()
        val count = results.count { it }
        if (count > 0) preparedVersion++
        count
    }

    /** 解码并缩放单张图标，成功后写入 [prepared] 并释放对应的源 PNG 字节。 */
    private fun prepareOne(packageName: String, sizePx: Int): Boolean {
        if (prepared.containsKey(packageName)) {
            sourceCache.remove(packageName)
            return true
        }
        val source = sourceCache.remove(packageName) ?: return false
        val bitmap = decodeIcon(source, sizePx) ?: return false
        prepared[packageName] = bitmap
        return true
    }

    /** 仅从内存中移除单个应用的图标缓存（如应用卸载），零磁盘 I/O。 */
    fun evict(packageName: String) {
        sourceCache.remove(packageName)
        prepared.remove(packageName)
    }

    /**
     * 清空全部内存图标缓存（零磁盘 I/O）。
     * 断连时在主线程可常量时间完成；下次重连时手机端会重置 IconHashGate 并重新下发图标。
     */
    fun clear() {
        sourceCache.clear()
        prepared.clear()
        preparedVersion++
    }

    companion object {
        internal const val LEGACY_ICON_SUFFIX = "_src.png"

        private fun decodeAndScaleIcon(source: ByteArray, sizePx: Int): ImageBitmap? {
            return try {
                val decoded = BitmapFactory.decodeByteArray(source, 0, source.size) ?: return null
                val resized = if (decoded.width != sizePx || decoded.height != sizePx) {
                    val scaled = Bitmap.createScaledBitmap(decoded, sizePx, sizePx, true)
                    if (scaled !== decoded) decoded.recycle() // 及时回收 192x192 中间位图
                    scaled
                } else {
                    decoded
                }
                resized.asImageBitmap()
            } catch (_: Exception) {
                null
            }
        }

        /**
         * 启动时一次性异步清理旧版本遗留在 eMMC 目录中的 `*_src.png` 文件。
         * 固定运行于 `Dispatchers.IO`，不阻塞 `ServerApp.onCreate()` 主线程。
         */
        fun cleanupLegacyDiskCacheAsync(
            legacyDir: File,
            scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        ): Job = scope.launch(Dispatchers.IO) {
            cleanupLegacyDiskCache(legacyDir)
        }

        /** 同步删除旧版磁盘目录中的 `*_src.png` 文件，返回实际删除的文件数。 */
        internal fun cleanupLegacyDiskCache(legacyDir: File): Int {
            if (!legacyDir.exists() || !legacyDir.isDirectory) return 0
            var deleted = 0
            try {
                legacyDir.listFiles { file ->
                    file.isFile && file.name.endsWith(LEGACY_ICON_SUFFIX)
                }?.forEach { file ->
                    if (file.delete()) deleted++
                }
            } catch (_: Exception) {
                // 清理旧文件失败不影响正常启动与内存图标缓存
            }
            return deleted
        }
    }
}
