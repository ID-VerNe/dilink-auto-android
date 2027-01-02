package com.dilinkauto.desktop.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.AlphaComposite
import java.awt.Color
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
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

    fun `SwingVideoView 暴露非空无障碍名称与描述`() {
        val view = SwingVideoView()
        assertEquals(SwingVideoView.ACCESSIBLE_NAME, view.accessibleContext.accessibleName)
        assertEquals(SwingVideoView.ACCESSIBLE_DESCRIPTION, view.accessibleContext.accessibleDescription)
    }

    @Test
    fun `默认可聚焦且启用焦点穿越键以允许 Tab 离开`() {
        val view = SwingVideoView()
        assertTrue("SwingVideoView 必须可聚焦以支持键盘操作", view.isFocusable)
        assertTrue("必须启用 focusTraversalKeysEnabled 避免 Tab 陷入 AWT 组件", view.focusTraversalKeysEnabled)
        assertTrue("必须注册 FocusListener 以在聚焦变化时重绘边框", view.focusListeners.isNotEmpty())
        assertTrue("必须注册 KeyListener 以桥接键盘输入", view.keyListeners.isNotEmpty())
    }

    @Test
    fun `方向键与 Shift 加方向键移动准星并在边界夹紧`() {
        val view = SwingVideoView()
        assertEquals(0.5f, view.reticleX, 1e-4f)
        assertEquals(0.5f, view.reticleY, 1e-4f)

        val right = keyEvent(view, KeyEvent.VK_RIGHT)
        view.handleKeyPressed(right)
        assertTrue(right.isConsumed)
        assertEquals(0.55f, view.reticleX, 1e-4f)

        val shiftUp = keyEvent(view, KeyEvent.VK_UP, InputEvent.SHIFT_DOWN_MASK)
        view.handleKeyPressed(shiftUp)
        assertTrue(shiftUp.isConsumed)
        assertEquals(0.49f, view.reticleY, 1e-4f)

        // 连续向左移动超过边界，应夹紧在 0f
        repeat(20) { view.handleKeyPressed(keyEvent(view, KeyEvent.VK_LEFT)) }
        assertEquals(0f, view.reticleX, 1e-4f)

        // 连续向下移动超过边界，应夹紧在 1f
        repeat(20) { view.handleKeyPressed(keyEvent(view, KeyEvent.VK_DOWN)) }
        assertEquals(1f, view.reticleY, 1e-4f)
    }

    @Test
    fun `Enter 与 Space 在当前准星坐标派发归一化点击`() {
        val events = mutableListOf<Triple<String, Float, Float>>()
        val view = SwingVideoView(
            onTouchDown = { x, y -> events += Triple("down", x, y) },
            onTouchUp = { x, y -> events += Triple("up", x, y) },
        )

        view.handleKeyPressed(keyEvent(view, KeyEvent.VK_RIGHT))
        view.handleKeyPressed(keyEvent(view, KeyEvent.VK_DOWN))
        // 准星应位于 (0.55, 0.55)
        val enter = keyEvent(view, KeyEvent.VK_ENTER)
        view.handleKeyPressed(enter)
        assertTrue(enter.isConsumed)

        assertEquals(2, events.size)
        assertEquals("down", events[0].first)
        assertEquals(0.55f, events[0].second, 1e-4f)
        assertEquals(0.55f, events[0].third, 1e-4f)
        assertEquals("up", events[1].first)
        assertEquals(0.55f, events[1].second, 1e-4f)
        assertEquals(0.55f, events[1].third, 1e-4f)

        events.clear()
        val space = keyEvent(view, KeyEvent.VK_SPACE)
        view.handleKeyPressed(space)
        assertTrue(space.isConsumed)
        assertEquals(listOf("down", "up"), events.map { it.first })
        assertEquals(0.55f, events[0].second, 1e-4f)
        assertEquals(0.55f, events[0].third, 1e-4f)
    }

    @Test
    fun `PageDown 与 PageUp 派发对应方向的纵向触摸拖动`() {
        val downEvents = mutableListOf<Pair<Float, Float>>()
        val moveEvents = mutableListOf<Pair<Float, Float>>()
        val upEvents = mutableListOf<Pair<Float, Float>>()
        val view = SwingVideoView(
            onTouchDown = { x, y -> downEvents += x to y },
            onTouchMove = { x, y -> moveEvents += x to y },
            onTouchUp = { x, y -> upEvents += x to y },
        )

        // PageDown：向下翻页 → 手指从下往上滑（endY < startY）
        val pageDown = keyEvent(view, KeyEvent.VK_PAGE_DOWN)
        view.handleKeyPressed(pageDown)
        assertTrue(pageDown.isConsumed)
        assertEquals(1, downEvents.size)
        assertTrue("纵向滑动必须包含中间 MOVE 事件", moveEvents.isNotEmpty())
        assertEquals(1, upEvents.size)
        assertTrue("PageDown 应向上滑动（endY < startY）", upEvents[0].second < downEvents[0].second)

        downEvents.clear()
        moveEvents.clear()
        upEvents.clear()

        // PageUp：向上翻页 → 手指从上往下滑（endY > startY）
        val pageUp = keyEvent(view, KeyEvent.VK_PAGE_UP)
        view.handleKeyPressed(pageUp)
        assertTrue(pageUp.isConsumed)
        assertEquals(1, downEvents.size)
        assertTrue(moveEvents.isNotEmpty())
        assertEquals(1, upEvents.size)
        assertTrue("PageUp 应向下滑动（endY > startY）", upEvents[0].second > downEvents[0].second)
    }

    @Test
    fun `Escape 与 Alt+Home 与 F11 正确转发到上层回调`() {
        var backCount = 0
        var homeCount = 0
        var fullscreenCount = 0
        val view = SwingVideoView(
            onGoBack = { backCount++ },
            onGoHome = { homeCount++ },
            onToggleFullscreen = { fullscreenCount++ },
        )

        val esc = keyEvent(view, KeyEvent.VK_ESCAPE)
        view.handleKeyPressed(esc)
        assertTrue(esc.isConsumed)
        assertEquals(1, backCount)

        // 单独按 Home 不应误触发主页
        val plainHome = keyEvent(view, KeyEvent.VK_HOME)
        view.handleKeyPressed(plainHome)
        assertFalse(plainHome.isConsumed)
        assertEquals(0, homeCount)

        val altHome = keyEvent(view, KeyEvent.VK_HOME, InputEvent.ALT_DOWN_MASK)
        view.handleKeyPressed(altHome)
        assertTrue(altHome.isConsumed)
        assertEquals(1, homeCount)

        val f11 = keyEvent(view, KeyEvent.VK_F11)
        view.handleKeyPressed(f11)
        assertTrue(f11.isConsumed)
        assertEquals(1, fullscreenCount)
    }

    @Test
    fun `聚焦时绘制外黑内白双层焦点边框与准星，未聚焦时不绘制`() {
        val view = SwingVideoView()
        view.setSize(100, 80)

        // 未聚焦：角落与中心均为纯黑背景
        val unfocused = BufferedImage(100, 80, BufferedImage.TYPE_INT_RGB)
        val g1 = unfocused.createGraphics()
        view.paint(g1)
        g1.dispose()
        assertEquals(0x000000, unfocused.getRGB(0, 0) and 0xFFFFFF)
        assertEquals(0x000000, unfocused.getRGB(50, 40) and 0xFFFFFF)

        // 聚焦：外层 2px 为 #000000 衬底，内缩 2px 为 #FFFFFF 焦点环，中心绘有准星
        view.forceFocusOverlayForTest = true
        val focused = BufferedImage(100, 80, BufferedImage.TYPE_INT_RGB)
        val g2 = focused.createGraphics()
        view.paint(g2)
        g2.dispose()
        assertEquals("左上角外层 2px 应为纯黑衬底", 0x000000, focused.getRGB(0, 0) and 0xFFFFFF)
        assertEquals("外层第 2 像素仍为纯黑衬底", 0x000000, focused.getRGB(1, 1) and 0xFFFFFF)
        assertEquals("内缩 2px 应为纯白焦点环", 0xFFFFFF, focused.getRGB(2, 2) and 0xFFFFFF)
        assertEquals("内层第 2 像素仍应为纯白焦点环", 0xFFFFFF, focused.getRGB(3, 3) and 0xFFFFFF)
        assertEquals("右下角外缘应为纯黑衬底", 0x000000, focused.getRGB(99, 79) and 0xFFFFFF)
        assertEquals("右下角内缩 2px 应为纯白焦点环", 0xFFFFFF, focused.getRGB(97, 77) and 0xFFFFFF)
        assertEquals("中心十字线应绘制白色准星", 0xFFFFFF, focused.getRGB(50, 40) and 0xFFFFFF)
    }

    @Test
    fun `纯白视频帧聚焦时四边均同时绘制外层纯黑与内层纯白焦点环`() {
        val view = SwingVideoView()
        view.setSize(100, 80)
        view.setFrame(image(100, 80, Color.WHITE.rgb))
        view.forceFocusOverlayForTest = true

        val canvas = BufferedImage(100, 80, BufferedImage.TYPE_INT_RGB)
        val g = canvas.createGraphics()
        view.paint(g)
        g.dispose()

        // 顶部中点：y=0..1 纯黑，y=2..3 纯白
        assertEquals("顶部外层 y=0 应为纯黑", 0x000000, canvas.getRGB(50, 0) and 0xFFFFFF)
        assertEquals("顶部外层 y=1 应为纯黑", 0x000000, canvas.getRGB(50, 1) and 0xFFFFFF)
        assertEquals("顶部内层 y=2 应为纯白", 0xFFFFFF, canvas.getRGB(50, 2) and 0xFFFFFF)
        assertEquals("顶部内层 y=3 应为纯白", 0xFFFFFF, canvas.getRGB(50, 3) and 0xFFFFFF)

        // 底部中点：y=78..79 纯黑，y=76..77 纯白
        assertEquals("底部外层 y=79 应为纯黑", 0x000000, canvas.getRGB(50, 79) and 0xFFFFFF)
        assertEquals("底部外层 y=78 应为纯黑", 0x000000, canvas.getRGB(50, 78) and 0xFFFFFF)
        assertEquals("底部内层 y=77 应为纯白", 0xFFFFFF, canvas.getRGB(50, 77) and 0xFFFFFF)
        assertEquals("底部内层 y=76 应为纯白", 0xFFFFFF, canvas.getRGB(50, 76) and 0xFFFFFF)

        // 左侧中点：x=0..1 纯黑，x=2..3 纯白
        assertEquals("左侧外层 x=0 应为纯黑", 0x000000, canvas.getRGB(0, 40) and 0xFFFFFF)
        assertEquals("左侧外层 x=1 应为纯黑", 0x000000, canvas.getRGB(1, 40) and 0xFFFFFF)
        assertEquals("左侧内层 x=2 应为纯白", 0xFFFFFF, canvas.getRGB(2, 40) and 0xFFFFFF)
        assertEquals("左侧内层 x=3 应为纯白", 0xFFFFFF, canvas.getRGB(3, 40) and 0xFFFFFF)

        // 右侧中点：x=98..99 纯黑，x=96..97 纯白
        assertEquals("右侧外层 x=99 应为纯黑", 0x000000, canvas.getRGB(99, 40) and 0xFFFFFF)
        assertEquals("右侧外层 x=98 应为纯黑", 0x000000, canvas.getRGB(98, 40) and 0xFFFFFF)
        assertEquals("右侧内层 x=97 应为纯白", 0xFFFFFF, canvas.getRGB(97, 40) and 0xFFFFFF)
        assertEquals("右侧内层 x=96 应为纯白", 0xFFFFFF, canvas.getRGB(96, 40) and 0xFFFFFF)

        // 极小容器尺寸保护：不抛出异常
        view.setSize(4, 4)
        val tiny = BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB)
        val gTiny = tiny.createGraphics()
        view.paint(gTiny)
        gTiny.dispose()
    }

    @Test
    fun `鼠标滚轮在视频内容区上下滚动派发完整触摸滑动序列`() {
        val events = mutableListOf<Triple<String, Float, Float>>()
        val view = SwingVideoView(
            onTouchDown = { x, y -> events += Triple("down", x, y) },
            onTouchMove = { x, y -> events += Triple("move", x, y) },
            onTouchUp = { x, y -> events += Triple("up", x, y) },
        )
        view.setSize(100, 100)
        view.setFrame(image(100, 100, red))
        assertTrue("必须注册 MouseWheelListener", view.mouseWheelListeners.isNotEmpty())

        // 向下滚动（wheelRotation = +1）：手指从下往上滑（endY < startY）
        view.handleMouseWheelMoved(wheelEvent(view, x = 30, y = 50, wheelRotation = 1))
        view.flushPendingWheelSwipe()
        assertEquals(listOf("down", "move", "move", "move", "move", "up"), events.map { it.first })
        assertEquals(0.30f, events.first().second, 1e-2f)
        assertTrue("向下滚动应产生向上滑动（endY < startY）", events.last().third < events.first().third)

        events.clear()

        // 向上滚动（wheelRotation = -1）：手指从上往下滑（endY > startY）
        view.handleMouseWheelMoved(wheelEvent(view, x = 70, y = 50, wheelRotation = -1))
        view.flushPendingWheelSwipe()
        assertEquals(listOf("down", "move", "move", "move", "move", "up"), events.map { it.first })
        assertEquals(0.70f, events.first().second, 1e-2f)
        assertTrue("向上滚动应产生向下滑动（endY > startY）", events.last().third > events.first().third)
    }

    @Test
    fun `快速连续滚轮刻度在单次刷新中合并为单段触摸序列且左键拖拽期间忽略滚轮`() {
        val events = mutableListOf<Triple<String, Float, Float>>()
        val view = SwingVideoView(
            onTouchDown = { x, y -> events += Triple("down", x, y) },
            onTouchMove = { x, y -> events += Triple("move", x, y) },
            onTouchUp = { x, y -> events += Triple("up", x, y) },
        )
        view.setSize(100, 100)
        view.setFrame(image(100, 100, red))

        // 连续 3 次快速向下滚动合并为一次完整 DOWN → MOVE×4 → UP
        repeat(3) {
            view.handleMouseWheelMoved(wheelEvent(view, x = 50, y = 50, wheelRotation = 1))
        }
        view.flushPendingWheelSwipe()
        assertEquals(1, events.count { it.first == "down" })
        assertEquals(4, events.count { it.first == "move" })
        assertEquals(1, events.count { it.first == "up" })
        val coalescedSpan = events.first().third - events.last().third
        assertTrue("多次刻度合并后滑动幅度应大于单刻度，实际=$coalescedSpan", coalescedSpan > 0.30f)

        events.clear()

        // 左键拖拽期间滚轮事件必须被忽略，避免与 InputSender 单指状态重叠
        view.handleMousePressed(
            mouseEvent(view, MouseEvent.MOUSE_PRESSED, x = 50, y = 50, button = MouseEvent.BUTTON1),
        )
        view.handleMouseWheelMoved(wheelEvent(view, x = 50, y = 50, wheelRotation = 1))
        view.flushPendingWheelSwipe()
        assertEquals(listOf("down"), events.map { it.first })

        view.handleMouseReleased(
            mouseEvent(view, MouseEvent.MOUSE_RELEASED, x = 50, y = 50, button = MouseEvent.BUTTON1),
        )
        assertEquals(listOf("down", "up"), events.map { it.first })
    }

    @Test
    fun `右键返回与中键主页仅在视频内容区内生效`() {
        var backCount = 0
        var homeCount = 0
        val view = SwingVideoView(
            onGoBack = { backCount++ },
            onGoHome = { homeCount++ },
        )
        // 200x100 容器放 100x100 画面：左右各有 50px 黑边，内容区为 x in [50, 150)
        view.setSize(200, 100)
        view.setFrame(image(100, 100, red))

        // 黑边区域右键与中键不触发回调
        view.handleMousePressed(
            mouseEvent(view, MouseEvent.MOUSE_PRESSED, x = 10, y = 50, button = MouseEvent.BUTTON3),
        )
        view.handleMousePressed(
            mouseEvent(view, MouseEvent.MOUSE_PRESSED, x = 10, y = 50, button = MouseEvent.BUTTON2),
        )
        assertEquals(0, backCount)
        assertEquals(0, homeCount)

        // 视频内容区内右键触发返回，中键触发主页
        view.handleMousePressed(
            mouseEvent(view, MouseEvent.MOUSE_PRESSED, x = 100, y = 50, button = MouseEvent.BUTTON3),
        )
        view.handleMousePressed(
            mouseEvent(view, MouseEvent.MOUSE_PRESSED, x = 100, y = 50, button = MouseEvent.BUTTON2),
        )
        assertEquals(1, backCount)
        assertEquals(1, homeCount)
    }

    @Test
    fun `鼠标点击请求焦点但不绘制准星，Tab 聚焦与方向键显示边框与准星，F1 触发快捷键面板`() {
        var shortcutsToggleCount = 0
        val view = SwingVideoView().apply {
            onToggleShortcuts = { shortcutsToggleCount++ }
        }
        view.setSize(100, 80)
        view.setFrame(image(100, 80, Color.BLACK.rgb))

        // 1. 鼠标点击：请求焦点、保持指针模态（不绘制边框与准星）
        view.handleMousePressed(
            mouseEvent(view, MouseEvent.MOUSE_PRESSED, x = 50, y = 40, button = MouseEvent.BUTTON1),
        )
        assertTrue("鼠标点击应调用 requestFocusInWindow()", view.pointerFocusRequestsForTest >= 1)
        assertFalse("鼠标点击后不应进入键盘准星模态", view.keyboardFocusMode)

        view.simulateFocusOwnerForTest = true
        val pointerFocused = BufferedImage(100, 80, BufferedImage.TYPE_INT_RGB)
        val gPointer = pointerFocused.createGraphics()
        view.paint(gPointer)
        gPointer.dispose()
        assertEquals("指针聚焦时左上角不应绘制焦点边框", 0x000000, pointerFocused.getRGB(0, 0) and 0xFFFFFF)
        assertEquals("指针聚焦时中心不应绘制准星", 0x000000, pointerFocused.getRGB(50, 40) and 0xFFFFFF)

        // 2. 指针聚焦后按方向键：切换为键盘模态并绘制外黑内白双层焦点边框与准星
        view.handleKeyPressed(keyEvent(view, KeyEvent.VK_RIGHT))
        assertTrue("按方向键应进入键盘准星模态", view.keyboardFocusMode)
        val arrowFocused = BufferedImage(100, 80, BufferedImage.TYPE_INT_RGB)
        val gArrow = arrowFocused.createGraphics()
        view.paint(gArrow)
        gArrow.dispose()
        assertEquals("方向键后左上角外层应为纯黑衬底", 0x000000, arrowFocused.getRGB(0, 0) and 0xFFFFFF)
        assertEquals("方向键后内缩 2px 应绘制纯白焦点边框", 0xFFFFFF, arrowFocused.getRGB(2, 2) and 0xFFFFFF)

        // 3. 失焦后通过 Tab 切入（handleFocusGained）：直接进入键盘模态
        view.handleFocusLost()
        assertFalse(view.keyboardFocusMode)
        view.handleFocusGained()
        assertTrue("Tab 聚焦应进入键盘模态", view.keyboardFocusMode)

        // 4. F1 触发快捷键面板回调并消费事件
        val f1 = keyEvent(view, KeyEvent.VK_F1)
        view.handleKeyPressed(f1)
        assertTrue(f1.isConsumed)
        assertEquals(1, shortcutsToggleCount)
    }

    @Test
    fun `指针模式下按 Enter 或 Space 不派发触摸也不消费，进入准星模式后才点击`() {
        val events = mutableListOf<Triple<String, Float, Float>>()
        val view = SwingVideoView(
            onTouchDown = { x, y -> events += Triple("down", x, y) },
            onTouchUp = { x, y -> events += Triple("up", x, y) },
        )
        view.setSize(100, 100)
        view.setFrame(image(100, 100, red))

        // 默认或鼠标点击（requestPointerFocus）后 keyboardFocusMode 为 false
        view.handleMousePressed(
            mouseEvent(view, MouseEvent.MOUSE_PRESSED, x = 20, y = 20, button = MouseEvent.BUTTON1),
        )
        view.handleMouseReleased(
            mouseEvent(view, MouseEvent.MOUSE_RELEASED, x = 20, y = 20, button = MouseEvent.BUTTON1),
        )
        events.clear()
        assertFalse("鼠标点击后应处于指针模式", view.keyboardFocusMode)

        val enterInPointer = keyEvent(view, KeyEvent.VK_ENTER)
        view.handleKeyPressed(enterInPointer)
        assertFalse("指针模式下 Enter 不应消费事件", enterInPointer.isConsumed)
        assertTrue("指针模式下 Enter 不得派发隐藏准星点击", events.isEmpty())

        val spaceInPointer = keyEvent(view, KeyEvent.VK_SPACE)
        view.handleKeyPressed(spaceInPointer)
        assertFalse("指针模式下 Space 不应消费事件", spaceInPointer.isConsumed)
        assertTrue("指针模式下 Space 不得派发隐藏准星点击", events.isEmpty())

        // 按方向键显示准星后，Enter 与 Space 恢复点击
        view.handleKeyPressed(keyEvent(view, KeyEvent.VK_RIGHT))
        assertTrue("按方向键后应进入键盘准星模式", view.keyboardFocusMode)
        val enterInReticle = keyEvent(view, KeyEvent.VK_ENTER)
        view.handleKeyPressed(enterInReticle)
        assertTrue(enterInReticle.isConsumed)
        assertEquals(listOf("down", "up"), events.map { it.first })
    }

    @Test
    fun `Escape 在快捷键面板打开时优先关闭面板而不触发返回`() {
        var backCount = 0
        var shortcutsOpen = true
        val view = SwingVideoView(onGoBack = { backCount++ }).apply {
            onDismissShortcuts = {
                if (shortcutsOpen) {
                    shortcutsOpen = false
                    true
                } else {
                    false
                }
            }
        }

        val firstEsc = keyEvent(view, KeyEvent.VK_ESCAPE)
        view.handleKeyPressed(firstEsc)
        assertTrue(firstEsc.isConsumed)
        assertFalse("首次 Esc 应优先关闭快捷键面板", shortcutsOpen)
        assertEquals("关闭快捷键面板时不得同时触发返回", 0, backCount)

        val secondEsc = keyEvent(view, KeyEvent.VK_ESCAPE)
        view.handleKeyPressed(secondEsc)
        assertTrue(secondEsc.isConsumed)
        assertEquals("面板关闭后再按 Esc 应触发返回", 1, backCount)
    }

    @Test
    fun `无障碍描述完整覆盖鼠标滚轮右键与键盘快捷键`() {
        val view = SwingVideoView()
        val description = view.accessibleContext.accessibleDescription
        assertEquals(SwingVideoView.ACCESSIBLE_DESCRIPTION, description)
        assertTrue(description.contains("滚轮"))
        assertTrue(description.contains("右键"))
        assertTrue(description.contains("方向键"))
        assertTrue(description.contains("Esc"))
        assertTrue(description.contains("F1"))
    }

    private fun keyEvent(view: SwingVideoView, keyCode: Int, modifiers: Int = 0): KeyEvent =
        KeyEvent(view, KeyEvent.KEY_PRESSED, 0L, modifiers, keyCode, KeyEvent.CHAR_UNDEFINED)

    private fun mouseEvent(
        view: SwingVideoView,
        id: Int,
        x: Int,
        y: Int,
        button: Int,
    ): MouseEvent = MouseEvent(view, id, 0L, 0, x, y, 1, false, button)

    private fun wheelEvent(
        view: SwingVideoView,
        x: Int,
        y: Int,
        wheelRotation: Int,
    ): MouseWheelEvent = MouseWheelEvent(
        view,
        MouseEvent.MOUSE_WHEEL,
        0L,
        0,
        x,
        y,
        0,
        false,
        MouseWheelEvent.WHEEL_UNIT_SCROLL,
        3,
        wheelRotation,
    )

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
