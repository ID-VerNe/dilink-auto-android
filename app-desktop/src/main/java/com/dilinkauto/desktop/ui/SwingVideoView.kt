package com.dilinkauto.desktop.ui

import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.MouseMotionAdapter
import java.awt.image.BufferedImage
import javax.swing.JComponent
import kotlin.math.roundToInt

/**
 * 视频画面组件：等比缩放（letterbox）绘制"最近一帧"解码图像，并把鼠标手势与键盘操控
 * 换算成归一化触摸坐标或导航回调上报给上层。
 *
 * 职责边界（SRP）：只做"绘制 + 坐标换算 + 键鼠输入桥接"，不碰解码、网络与输入协议；
 * 帧由解码线程通过 [setFrame] 投递，手势与快捷键通过构造参数回调上报。
 * 放在 Compose `SwingPanel` 里使用——不每帧重建 Compose ImageBitmap（计划 6.3）。
 *
 * 帧交接（audit WIN-05）：解码线程交给我们的那张 `BufferedImage` 是**复用的**
 * （JavaCV 的设计），所以本组件在 [setFrame] 里立刻拷一份自己的副本；绘制在 EDT 上
 * 从 EDT 独占的缓冲进行 —— 三条线程各碰各的图，没有共享可变像素。
 *
 * 键盘无障碍（WCAG 2.2 SC 2.1.1 / 2.1.2 / 2.4.7 / 1.4.11）：
 *  - 开启 `isFocusable` 与 `focusTraversalKeysEnabled`，保证 `Tab` / `Shift+Tab` 可顺畅进出 AWT 组件；
 *  - 持有键盘焦点时绘制 2px `#FFFFFF` 焦点边框与归一化准星（鼠标用户未聚焦时不遮挡画面）；
 *  - 方向键（`Shift+方向键` 精细步进）移动准星，`Enter`/`Space` 发送点击，
 *    `PageUp`/`PageDown` 发送纵向滑动，`Escape` 触发返回，`Alt+Home` 触发主页，`F11` 切换全屏。
 */
class SwingVideoView(
    private val onTouchDown: (Float, Float) -> Unit = { _, _ -> },
    private val onTouchMove: (Float, Float) -> Unit = { _, _ -> },
    private val onTouchUp: (Float, Float) -> Unit = { _, _ -> },
    private val onGoBack: () -> Unit = {},
    private val onGoHome: () -> Unit = {},
    @Volatile var onToggleFullscreen: () -> Unit = {},
) : JComponent() {

    /**
     * 帧交接锁（audit WIN-05）。
     *
     * 解码线程写 [latest]、EDT 取帧都在它内部完成，所以"解码线程正在改写的那张图"
     * 不可能同时被 EDT 读到。锁只覆盖两次同尺寸像素拷贝（各约 1ms @720p），
     * 绘制本身在锁外进行。
     */
    private val frameLock = Any()

    /** 解码线程投递来的最新一帧（本组件自己持有的副本，不再受解码线程影响）。 */
    private var latest: BufferedImage? = null

    /** EDT 独占的绘制缓冲：绘制在锁外发生，所以不能直接画 [latest]。 */
    private var paintBuffer: BufferedImage? = null
    private var paintStale = true

    /** 手势是否已开始（左键在内容区内按下）。 */
    private var dragging = false

    /** 键盘准星的归一化坐标（0..1，相对视频内容区），默认居中。 */
    internal var reticleX: Float = 0.5f
        private set
    internal var reticleY: Float = 0.5f
        private set

    /** 测试专用：无头环境下无法获取真实 AWT 窗口焦点时，用于验证焦点边框与准星绘制。 */
    internal var forceFocusOverlayForTest: Boolean = false

    init {
        isOpaque = true
        background = Color.BLACK
        isFocusable = true
        focusTraversalKeysEnabled = true

        addFocusListener(object : FocusAdapter() {
            override fun focusGained(e: FocusEvent) {
                repaint()
            }

            override fun focusLost(e: FocusEvent) {
                repaint()
            }
        })

        addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                handleKeyPressed(e)
            }
        })

        addMouseListener(object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                if (e.button != MouseEvent.BUTTON1) return
                val n = normalizedOrNull(e.x, e.y) ?: return
                dragging = true
                onTouchDown(n.x, n.y)
            }

            override fun mouseReleased(e: MouseEvent) {
                if (e.button != MouseEvent.BUTTON1 || !dragging) return
                dragging = false
                // 抬起时即使指针已在黑边上也继续上报（clamp），避免手机侧手指卡住。
                val n = normalizedClamped(e.x, e.y)
                onTouchUp(n.x, n.y)
            }
        })
        addMouseMotionListener(object : MouseMotionAdapter() {
            override fun mouseDragged(e: MouseEvent) {
                if (!dragging) return
                val n = normalizedClamped(e.x, e.y)
                onTouchMove(n.x, n.y)
            }
        })
    }

    /**
     * 处理键盘按下事件；与 `KeyListener` 分离以便单测直接触发并校验消费状态。
     */
    internal fun handleKeyPressed(e: KeyEvent) {
        val step = if (e.isShiftDown) RETICLE_STEP_FINE else RETICLE_STEP_COARSE
        when (e.keyCode) {
            KeyEvent.VK_LEFT -> {
                moveReticle(-step, 0f)
                e.consume()
            }

            KeyEvent.VK_RIGHT -> {
                moveReticle(step, 0f)
                e.consume()
            }

            KeyEvent.VK_UP -> {
                moveReticle(0f, -step)
                e.consume()
            }

            KeyEvent.VK_DOWN -> {
                moveReticle(0f, step)
                e.consume()
            }

            KeyEvent.VK_ENTER, KeyEvent.VK_SPACE -> {
                onTouchDown(reticleX, reticleY)
                onTouchUp(reticleX, reticleY)
                e.consume()
            }

            KeyEvent.VK_PAGE_UP -> {
                // PageUp = 向上翻页（内容向下滚，手指从上往下滑）
                performVerticalSwipe(scrollDown = false)
                e.consume()
            }

            KeyEvent.VK_PAGE_DOWN -> {
                // PageDown = 向下翻页（内容向上滚，手指从下往上滑）
                performVerticalSwipe(scrollDown = true)
                e.consume()
            }

            KeyEvent.VK_ESCAPE -> {
                onGoBack()
                e.consume()
            }

            KeyEvent.VK_HOME -> {
                if (e.isAltDown) {
                    onGoHome()
                    e.consume()
                }
            }

            KeyEvent.VK_F11 -> {
                onToggleFullscreen()
                e.consume()
            }
        }
    }

    private fun moveReticle(dx: Float, dy: Float) {
        reticleX = (reticleX + dx).coerceIn(0f, 1f)
        reticleY = (reticleY + dy).coerceIn(0f, 1f)
        repaint()
    }

    /** 在当前准星横坐标处执行纵向触摸滑动（含中间 MOVE 步进，确保 Android 手势识别生效）。 */
    private fun performVerticalSwipe(scrollDown: Boolean) {
        val x = reticleX
        val startY: Float
        val endY: Float
        if (scrollDown) {
            startY = (reticleY + SWIPE_HALF_SPAN).coerceIn(0.25f, 0.90f)
            endY = (startY - SWIPE_SPAN).coerceIn(0.10f, 0.75f)
        } else {
            startY = (reticleY - SWIPE_HALF_SPAN).coerceIn(0.10f, 0.75f)
            endY = (startY + SWIPE_SPAN).coerceIn(0.25f, 0.90f)
        }
        onTouchDown(x, startY)
        for (step in 1..SWIPE_MOVE_STEPS) {
            val fraction = step.toFloat() / (SWIPE_MOVE_STEPS + 1)
            val y = startY + (endY - startY) * fraction
            onTouchMove(x, y)
        }
        onTouchUp(x, endY)
    }

    /**
     * 投递最新一帧并请求重绘（可在任意线程调用，`repaint` 线程安全且会合并刷新）。
     *
     * **拷贝是必须的**：JavaCV 的 `Java2DFrameConverter` 对所有帧复用同一张
     * `BufferedImage`（javap 反汇编 javacv 1.5.10 证实），解码线程下一帧就会改写它，
     * 而 Swing 的绘制在 EDT 上异步发生 —— 只交换引用等于把一张正在被改写的图交出去
     * （撕裂，audit WIN-05）。拷贝量约一帧像素（720p ≈ 3.7MB），远低于每帧新建
     * `BufferedImage` 的分配 + GC 代价（那才是报告里不建议的做法）。
     */
    fun setFrame(image: BufferedImage) {
        synchronized(frameLock) {
            latest = blitInto(image, latest)
            paintStale = true
        }
        repaint()
    }

    override fun paintComponent(g: Graphics) {
        super.paintComponent(g)
        val image = frameForPainting()
        val g2 = g.create() as Graphics2D
        try {
            val fitted = if (image != null) {
                g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                val f = Letterbox.fit(width, height, image.width, image.height)
                g2.drawImage(image, f.x, f.y, f.width, f.height, null)
                f
            } else {
                null
            }
            if (isFocusOwner || forceFocusOverlayForTest) {
                paintFocusBorder(g2)
                paintReticle(g2, fitted)
            }
        } finally {
            g2.dispose()
        }
    }

    /** 绘制 2px 纯白焦点边框（相对 Color.BLACK 达到 21.0:1 对比度）。 */
    private fun paintFocusBorder(g2: Graphics2D) {
        val w = width
        val h = height
        if (w < FOCUS_BORDER_PX || h < FOCUS_BORDER_PX) return
        g2.color = Color.WHITE
        g2.fillRect(0, 0, w, FOCUS_BORDER_PX)
        g2.fillRect(0, h - FOCUS_BORDER_PX, w, FOCUS_BORDER_PX)
        g2.fillRect(0, 0, FOCUS_BORDER_PX, h)
        g2.fillRect(w - FOCUS_BORDER_PX, 0, FOCUS_BORDER_PX, h)
    }

    /** 在等比缩放后的视频内容区内绘制高对比度键盘准星（黑底描边 + 白前景，深浅画面均清晰可见）。 */
    private fun paintReticle(g2: Graphics2D, fitted: Letterbox.Fitted?) {
        val area = fitted ?: if (width > 0 && height > 0) Letterbox.Fitted(0, 0, width, height) else return
        val cx = (area.x + reticleX * area.width).roundToInt().coerceIn(area.x, area.x + area.width - 1)
        val cy = (area.y + reticleY * area.height).roundToInt().coerceIn(area.y, area.y + area.height - 1)
        val r = RETICLE_RADIUS_PX
        val arm = RETICLE_ARM_PX

        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)

        // 先画黑色外轮廓，保证在亮色手机画面上也有清晰对比度
        g2.color = Color.BLACK
        g2.stroke = BasicStroke(4f)
        g2.drawOval(cx - r, cy - r, r * 2, r * 2)
        g2.drawLine(cx - arm, cy, cx + arm, cy)
        g2.drawLine(cx, cy - arm, cx, cy + arm)

        // 再画纯白前景准星
        g2.color = Color.WHITE
        g2.stroke = BasicStroke(2f)
        g2.drawOval(cx - r, cy - r, r * 2, r * 2)
        g2.drawLine(cx - arm, cy, cx + arm, cy)
        g2.drawLine(cx, cy - arm, cx, cy + arm)
    }

    /**
     * 取一张可安全绘制的图：在锁内把最新一帧拷进 EDT 独占的 [paintBuffer]。
     * 没有新帧时直接复用上次那张（复用期间解码线程只写 [latest]）。
     */
    private fun frameForPainting(): BufferedImage? = synchronized(frameLock) {
        val source = latest ?: return null
        if (paintStale) {
            paintBuffer = blitInto(source, paintBuffer)
            paintStale = false
        }
        paintBuffer
    }

    /**
     * 测试可见（audit WIN-15）：与 [paintComponent] 完全同路的一次取帧，
     * 用于断言"源图改写不影响绘制内容"（WIN-05 的回归防线）。生产代码不要调用。
     */
    internal fun frameForPaintingForTest(): BufferedImage? = frameForPainting()

    /** 内容区内的归一化坐标；点黑边或尚无画面时返回 null。 */
    private fun normalizedOrNull(px: Int, py: Int): Letterbox.Normalized? {
        val (w, h) = latestSize() ?: return null
        return Letterbox.toNormalized(px, py, Letterbox.fit(width, height, w, h))
    }

    /** 归一化坐标（越界收敛到边界）；尚无画面时回落到 (0,0)。 */
    private fun normalizedClamped(px: Int, py: Int): Letterbox.Normalized {
        val (w, h) = latestSize() ?: return Letterbox.Normalized(0f, 0f)
        return Letterbox.toNormalizedClamped(px, py, Letterbox.fit(width, height, w, h))
    }

    /** 最近一帧的像素尺寸；尚无画面时为 null。 */
    private fun latestSize(): Pair<Int, Int>? = synchronized(frameLock) {
        latest?.let { it.width to it.height }
    }

    /**
     * 把 [source] 的像素拷进 [target]（尺寸/类型不符时新建一张），返回承载结果的缓冲。
     *
     * `AlphaComposite.Src` 让目标被完整覆盖，不做混合 —— 同尺寸下就是一次逐行 blit。
     */
    private fun blitInto(source: BufferedImage, target: BufferedImage?): BufferedImage {
        val out = if (target == null ||
            target.width != source.width ||
            target.height != source.height ||
            target.type != source.type
        ) {
            BufferedImage(source.width, source.height, source.type)
        } else {
            target
        }
        val g = out.createGraphics()
        try {
            g.composite = AlphaComposite.Src
            g.drawImage(source, 0, 0, null)
        } finally {
            g.dispose()
        }
        return out
    }

    private companion object {
        const val RETICLE_STEP_COARSE = 0.05f
        const val RETICLE_STEP_FINE = 0.01f
        const val SWIPE_SPAN = 0.35f
        const val SWIPE_HALF_SPAN = SWIPE_SPAN / 2f
        const val SWIPE_MOVE_STEPS = 4
        const val FOCUS_BORDER_PX = 2
        const val RETICLE_RADIUS_PX = 8
        const val RETICLE_ARM_PX = 14
    }
}
