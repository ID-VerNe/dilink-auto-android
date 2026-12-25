package com.dilinkauto.desktop.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.AlphaComposite
import java.awt.Color
import java.awt.image.BufferedImage

/**
 * [SwingVideoView] 的帧交接测试（audit WIN-15）。
 *
 * 锁定的正是 WIN-05 修复的语义：解码线程投递来的 `BufferedImage` 是**复用**的
 * （JavaCV 的设计），所以视图必须在 [SwingVideoView.setFrame] 里立刻拷贝 ——
 * 源图随后被解码线程改写，绘制路径拿到的内容不能跟着变。
 *
 * 不启动真实绘制（不碰 EDT / paintComponent）：断言走与绘制完全同路的
 * `frameForPaintingForTest()` 取帧。
 */
class SwingVideoViewTest {

    private val red = Color.RED.rgb
    private val green = Color.GREEN.rgb
    private val blue = Color.BLUE.rgb

    @Test
    fun `源图被解码线程改写后绘制内容不受影响`() {
        val view = SwingVideoView()
        val source = image(8, 8, red)
        view.setFrame(source)

        // 模拟 JavaCV 复用同一张缓冲：解码线程在下一帧原地改写源图
        val g = source.createGraphics()
        g.color = Color.GREEN
        g.fillRect(0, 0, source.width, source.height)
        g.dispose()

        val painted = view.frameForPaintingForTest()!!
        assertEquals(
            "setFrame 必须已经拷贝 —— 源图改写不得影响绘制内容（WIN-05）",
            0xFF0000,
            painted.getRGB(0, 0) and 0xFFFFFF,
        )
    }

    @Test
    fun `新帧到达后绘制内容跟随刷新`() {
        val view = SwingVideoView()
        view.setFrame(image(8, 8, red))
        assertEquals(0xFF0000, view.frameForPaintingForTest()!!.getRGB(0, 0) and 0xFFFFFF)

        view.setFrame(image(8, 8, green))
        assertEquals(0x00FF00, view.frameForPaintingForTest()!!.getRGB(0, 0) and 0xFFFFFF)
    }

    @Test
    fun `还没有帧时绘制路径取不到图`() {
        assertNull(SwingVideoView().frameForPaintingForTest())
    }

    @Test
    fun `帧尺寸变化后绘制缓冲跟随重建`() {
        val view = SwingVideoView()
        view.setFrame(image(8, 4, red))
        val first = view.frameForPaintingForTest()!!
        assertEquals(8, first.width)
        assertEquals(4, first.height)

        view.setFrame(image(4, 8, green))
        val second = view.frameForPaintingForTest()!!
        assertEquals(4, second.width)
        assertEquals(8, second.height)
        assertEquals(0x00FF00, second.getRGB(0, 0) and 0xFFFFFF)
    }

    @Test
    fun `SwingVideoView 暴露非空无障碍名称与描述`() {
        val view = SwingVideoView()
        assertEquals(SwingVideoView.ACCESSIBLE_NAME, view.accessibleContext.accessibleName)
        assertEquals(SwingVideoView.ACCESSIBLE_DESCRIPTION, view.accessibleContext.accessibleDescription)
    }

    @Test
    fun `绘制前连续多次 setFrame 返回最新帧且不改写当前 paintBuffer`() {
        val view = SwingVideoView()
        view.setFrame(image(8, 8, red))
        val currentPaint = view.frameForPaintingForTest()!!
        assertEquals(0xFF0000, currentPaint.getRGB(0, 0) and 0xFFFFFF)

        // 模拟 EDT 正在绘制 currentPaint 期间，解码线程连续投递多帧
        view.setFrame(image(8, 8, green))
        view.setFrame(image(8, 8, blue))

        // 正在被 EDT 绘制的 paintBuffer 必须保持原样（WIN-05 三缓冲隔离）
        assertEquals(
            "连续 setFrame 不得改写 EDT 当前持有的 paintBuffer",
            0xFF0000,
            currentPaint.getRGB(0, 0) and 0xFFFFFF,
        )

        // 下一次绘制取到的是最新一帧（跳过中间的 green）
        val nextPaint = view.frameForPaintingForTest()!!
        assertEquals(0x0000FF, nextPaint.getRGB(0, 0) and 0xFFFFFF)

        // 无新帧到达时直接复用同一张 paintBuffer
        assertSame(nextPaint, view.frameForPaintingForTest())
    }

    @Test
    fun `子图走 Graphics2D 回退拷贝且保持源图隔离`() {
        val parent = BufferedImage(16, 16, BufferedImage.TYPE_3BYTE_BGR).apply {
            val g = createGraphics()
            g.color = Color.RED
            g.fillRect(0, 0, 16, 16)
            g.color = Color.BLUE
            g.fillRect(8, 8, 8, 8)
            g.dispose()
        }
        val sub = parent.getSubimage(8, 8, 8, 8)

        val view = SwingVideoView()
        view.setFrame(sub)

        // 改写父图像素，确认回退路径同样满足 WIN-05 隔离
        val g = parent.createGraphics()
        g.color = Color.GREEN
        g.fillRect(0, 0, 16, 16)
        g.dispose()

        val painted = view.frameForPaintingForTest()!!
        assertEquals(8, painted.width)
        assertEquals(8, painted.height)
        assertEquals(0x0000FF, painted.getRGB(0, 0) and 0xFFFFFF)
        assertEquals(0x0000FF, painted.getRGB(7, 7) and 0xFFFFFF)
    }

    @Test
    fun `TYPE_INT_ARGB 走直接数组拷贝且保持源图隔离`() {
        val source = image(8, 8, blue, BufferedImage.TYPE_INT_ARGB)
        val view = SwingVideoView()
        view.setFrame(source)

        val g = source.createGraphics()
        g.color = Color.RED
        g.fillRect(0, 0, 8, 8)
        g.dispose()

        val painted = view.frameForPaintingForTest()!!
        assertEquals(BufferedImage.TYPE_INT_ARGB, painted.type)
        assertEquals(0x0000FF, painted.getRGB(0, 0) and 0xFFFFFF)
    }

    @Test
    fun `1080p TYPE_3BYTE_BGR 三缓冲直接拷贝吞吐优于基线双 Graphics2D blit`() {
        val width = 1920
        val height = 1080
        val source = image(width, height, red, BufferedImage.TYPE_3BYTE_BGR)
        val warmupFrames = 5
        val measuredFrames = 30

        // 基线：模拟旧实现每帧在锁内执行两次 Graphics2D blit（setFrame + frameForPainting）
        var baselineLatest: BufferedImage? = null
        var baselinePaint: BufferedImage? = null
        fun baselineBlit(src: BufferedImage, dst: BufferedImage?): BufferedImage {
            val out = if (dst == null || dst.width != src.width || dst.height != src.height || dst.type != src.type) {
                BufferedImage(src.width, src.height, src.type)
            } else {
                dst
            }
            val g = out.createGraphics()
            try {
                g.composite = AlphaComposite.Src
                g.drawImage(src, 0, 0, null)
            } finally {
                g.dispose()
            }
            return out
        }

        val view = SwingVideoView()

        // 预热 JIT 与缓冲分配
        repeat(warmupFrames) {
            baselineLatest = baselineBlit(source, baselineLatest)
            baselinePaint = baselineBlit(baselineLatest!!, baselinePaint)
            view.setFrame(source)
            view.frameForPaintingForTest()
        }

        val baselineStart = System.nanoTime()
        repeat(measuredFrames) {
            baselineLatest = baselineBlit(source, baselineLatest)
            baselinePaint = baselineBlit(baselineLatest!!, baselinePaint)
        }
        val baselineNanos = System.nanoTime() - baselineStart

        val tripleStart = System.nanoTime()
        var lastPainted: BufferedImage? = null
        repeat(measuredFrames) {
            view.setFrame(source)
            lastPainted = view.frameForPaintingForTest()
        }
        val tripleNanos = System.nanoTime() - tripleStart

        val baselineMsPerFrame = baselineNanos / 1_000_000.0 / measuredFrames
        val tripleMsPerFrame = tripleNanos / 1_000_000.0 / measuredFrames
        println(
            String.format(
                "1080p TYPE_3BYTE_BGR (%d frames): baseline=%.3f ms/frame, tripleBuffer=%.3f ms/frame, speedup=%.2fx",
                measuredFrames,
                baselineMsPerFrame,
                tripleMsPerFrame,
                baselineMsPerFrame / tripleMsPerFrame.coerceAtLeast(1e-6),
            ),
        )

        assertEquals(0xFF0000, lastPainted!!.getRGB(0, 0) and 0xFFFFFF)
        assertTrue(
            "三缓冲直接拷贝 (${"%.3f".format(tripleMsPerFrame)} ms/frame) 应快于基线双 Graphics2D blit (${"%.3f".format(baselineMsPerFrame)} ms/frame)",
            tripleNanos < baselineNanos,
        )
    }

    private fun image(
        width: Int,
        height: Int,
        rgb: Int,
        type: Int = BufferedImage.TYPE_3BYTE_BGR,
    ): BufferedImage =
        BufferedImage(width, height, type).apply {
            val g = createGraphics()
            g.color = Color(rgb)
            g.fillRect(0, 0, width, height)
            g.dispose()
        }
}
