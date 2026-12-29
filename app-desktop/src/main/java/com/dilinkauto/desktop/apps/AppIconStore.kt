package com.dilinkauto.desktop.apps

import com.dilinkauto.protocol.AppIconLimits
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.util.concurrent.ConcurrentHashMap
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream

/**
 * 应用图标缓存（会话内内存缓存，包名 → 已解码位图）。
 *
 * ── 为什么可以用内存缓存 ──
 * 手机侧 `AppListBuilder` 用 `lastSentIconHash` 按 `packageName.lastUpdateTime`
 * 抑制重复图标，且 `ConnectionService.cleanupSession()` 会调 `resetIconHashes()`
 * ——也就是说**每次重连都会重发全部图标**。因此桌面端不需要磁盘缓存，
 * 只要在会话存续期间记住已解码的位图即可；跨会话丢失也无所谓。
 *
 * ── 空图标语义 ──
 * `AppInfo.iconPng` 为空表示"手机侧认为你已经有这个图标了"（hash 未变，被抑制）。
 * 这时必须沿用上一次的位图，而不是把已有图标清掉，否则列表刷新一次图标就全没了。
 *
 * 线程模型：由数据帧分发协程（IO）单侧写入、UI 线程读取，故用 [ConcurrentHashMap]。
 */
class AppIconStore(
    private val decode: (ByteArray) -> BufferedImage? = ::decodePng,
) {
    private val icons = ConcurrentHashMap<String, BufferedImage>()

    /**
     * 存入（或沿用）某个包的图标，返回该包当前生效的位图。
     *
     * @param png 手机下发的 PNG 字节；为空或解码失败时沿用已有缓存。
     * @return 当前生效的位图，从未有过则为 null。
     */
    fun put(packageName: String, png: ByteArray): BufferedImage? {
        val existing = icons[packageName]
        if (png.isEmpty()) return existing
        val decoded = decode(png) ?: return existing
        icons[packageName] = decoded
        return decoded
    }

    fun get(packageName: String): BufferedImage? = icons[packageName]

    fun remove(packageName: String) {
        icons.remove(packageName)
    }

    // 没有 clear()：跨会话清缓存靠新建 store 实例（每代 AppCatalog 新的一个，
    // 见 AppCatalog 的 KDoc）。此前那个只被测试调用的 clear() 已删（audit WIN-10）。

    /** 当前缓存的图标数（供日志/测试断言用）。 */
    val size: Int get() = icons.size

    companion object {
        /**
         * 单张图标解码前的宽高上限（audit D-M5，引用 [AppIconLimits.MAX_ICON_DIM]）。
         *
         * PNG 是压缩格式，"几十 KB 的文件"完全可以是几千像素宽的位图 ——
         * 一张 8000x8000 的解码结果是 ~256MB 的 BufferedImage，而唯一的旧边界
         * （协议帧 128MB）远不够拦。应用列表图标 512 已经远超实际需要（手机
         * 启动器图标最大 192dp，约 1080px 的极端情况也不过 512 的一倍）。
         */
        const val MAX_ICON_DIM = AppIconLimits.MAX_ICON_DIM

        /**
         * 单张图标的**原始字节**上限（audit D-M5，引用 [AppIconLimits.MAX_ICON_BYTES]）。
         *
         * 解压炸弹的另一种形态是"合法尺寸、但被刻意撑大的 PNG"（极大 palette /
         * ancillary chunk）。1MB 足够任何真实图标（512x512 的 PNG 通常 < 300KB）。
         */
        const val MAX_ICON_BYTES = AppIconLimits.MAX_ICON_BYTES

        /**
         * 默认解码器：在单次纯内存 `ImageReader` 流程内完成 PNG header 尺寸校验与位图解码，
         * 失败或不合法时返回 null，由调用方决定回退策略。
         *
         * 使用 [MemoryCacheImageInputStream] 避免默认磁盘缓存流在临时目录创建文件，
         * 并在调用 `reader.read` 分配位图前先校验 [AppIconLimits.MAX_ICON_DIM]（audit D-M5）。
         */
        fun decodePng(png: ByteArray): BufferedImage? {
            if (png.size > AppIconLimits.MAX_ICON_BYTES) return null
            return runCatching {
                MemoryCacheImageInputStream(ByteArrayInputStream(png)).use { input ->
                    val readers = ImageIO.getImageReaders(input)
                    if (!readers.hasNext()) {
                        null
                    } else {
                        val reader = readers.next()
                        try {
                            reader.setInput(input, true, true)
                            val width = reader.getWidth(0)
                            val height = reader.getHeight(0)
                            val validDims = width in 1..AppIconLimits.MAX_ICON_DIM &&
                                height in 1..AppIconLimits.MAX_ICON_DIM
                            if (validDims) {
                                reader.read(0, reader.defaultReadParam)
                            } else {
                                null
                            }
                        } finally {
                            runCatching { reader.dispose() }
                        }
                    }
                }
            }.getOrNull()
        }
    }
}
