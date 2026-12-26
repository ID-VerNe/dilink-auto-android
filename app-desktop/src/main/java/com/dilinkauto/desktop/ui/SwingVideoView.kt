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
import java.awt.image.DataBufferByte
import java.awt.image.DataBufferInt
import javax.accessibility.AccessibleContext
import javax.accessibility.AccessibleRole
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
 * （JavaCV 的设计），所以本组件采用三缓冲（[writeBuffer] / [readyBuffer] / [paintBuffer]）：
 * 解码线程在 [frameLock] 外把源图拷入私有的 [writeBuffer]，再在 [frameLock] 内做 O(1)
 * 指针交换发布到 [readyBuffer]；EDT 在 [frameForPainting] 中于 [frameLock] 内将
 * [readyBuffer] 与 EDT 独占的 [paintBuffer] 互换，绘制全程在锁外进行 ——
 * 解码线程、中转槽、EDT 绘制缓冲三者互不共享可变像素。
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
     * 写缓冲串行锁：若多个非 EDT 线程并发调用 [setFrame]，用它保护 [writeBuffer]
     * 的锁外拷贝与发布顺序，同时绝不阻塞 EDT 取帧或鼠标坐标换算。
     */
    private val writeLock = Any()

    /**
     * 三缓冲指针交换锁（audit WIN-05）。
     *
     * 仅保护 [readyBuffer]、[paintBuffer] 与 [readyDirty] 的 O(1) 引用互换，
     * 像素拷贝与窗口绘制均在锁外执行。
     */
    private val frameLock = Any()

    /** 解码线程独占的写入槽（仅在 [writeLock] 内读写）。 */
    private var writeBuffer: BufferedImage? = null

    /** 已完成拷贝、等待 EDT 取走的就绪槽（仅在 [frameLock] 内交换）。 */
    private var readyBuffer: BufferedImage? = null

    /** EDT 独占的绘制缓冲：绘制在锁外发生，解码线程永远不会写入当前正在绘制的缓冲。 */
    private var paintBuffer: BufferedImage? = null
    private var readyDirty = false

    /** 最近一帧的像素尺寸（无锁发布给鼠标坐标换算，仅尺寸变化时更新）。 */
    @Volatile
    private var latestFrameSize: Pair<Int, Int>? = null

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
        // 通过 Swing AccessibleContext 向 Windows 读屏器（NVDA / 讲述人）暴露镜像画面名称与交互说明（WCAG 2.2 SC 1.1.1 / 4.1.2）。
        getAccessibleContext().apply {
            accessibleName = ACCESSIBLE_NAME
            accessibleDescription = ACCESSIBLE_DESCRIPTION
        }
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
     * （撕裂，audit WIN-05）。本方法在 [frameLock] 外将像素一次性直接拷入私有
     * [writeBuffer]，随后在 [frameLock] 内以 O(1) 交换指针发布到 [readyBuffer]。
     */
    fun setFrame(image: BufferedImage) {
        synchronized(writeLock) {
            val written = copyFrameInto(image, writeBuffer)
            synchronized(frameLock) {
                val previousReady = readyBuffer
                readyBuffer = written
                writeBuffer = previousReady
                readyDirty = true
            }
            val currentSize = latestFrameSize
            if (currentSize == null || currentSize.first != written.width || currentSize.second != written.height) {
                latestFrameSize = written.width to written.height
            }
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
     * 取一张可安全绘制的图：当有新帧就绪（[readyDirty] 为 true）时，在 [frameLock] 内
     * 以 O(1) 交换 [paintBuffer] 与 [readyBuffer]；无新帧时直接复用现有 [paintBuffer]。
     */
    private fun frameForPainting(): BufferedImage? = synchronized(frameLock) {
        if (readyDirty && readyBuffer != null) {
            val previousPaint = paintBuffer
            paintBuffer = readyBuffer
            readyBuffer = previousPaint
            readyDirty = false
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

    /** 最近一帧的像素尺寸；尚无画面时为 null（无锁读取，不阻塞鼠标输入）。 */
    private fun latestSize(): Pair<Int, Int>? = latestFrameSize

    /**
     * 把 [source] 的像素拷进 [target]（尺寸/类型不符时新建一张），返回承载结果的缓冲。
     *
     * 热路径（`TYPE_3BYTE_BGR` / `DataBufferByte`、`DataBufferInt` 等单 bank、零偏移、
     * 同 `SampleModel` 的标准栅格）走 `System.arraycopy` 直接拷贝，避免每帧创建与销毁
     * `Graphics2D`；子图或非标准栅格布局回退到 `Graphics2D` `AlphaComposite.Src` 绘制。
     */
    private fun copyFrameInto(source: BufferedImage, target: BufferedImage?): BufferedImage {
        val targetType = if (source.type == BufferedImage.TYPE_CUSTOM) {
            BufferedImage.TYPE_INT_ARGB
        } else {
            source.type
        }
        val out = if (target == null ||
            target.width != source.width ||
            target.height != source.height ||
            target.type != targetType
        ) {
            BufferedImage(source.width, source.height, targetType)
        } else {
            target
        }
        if (tryDirectRasterCopy(source, out)) {
            return out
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

    /**
     * 尝试通过 `System.arraycopy` 直接复制像素数组；布局不完全匹配（如子图、非零偏移、
     * 多 bank、不同 `SampleModel` 或自定义类型）时返回 false，交由 `Graphics2D` 回退路径处理。
     */
    private fun tryDirectRasterCopy(source: BufferedImage, target: BufferedImage): Boolean {
        if (source.type == BufferedImage.TYPE_CUSTOM || source.type != target.type) return false
        if (source.width != target.width || source.height != target.height) return false
        if (source.isAlphaPremultiplied != target.isAlphaPremultiplied) return false

        val srcRaster = source.raster
        val dstRaster = target.raster
        if (srcRaster.minX != 0 || srcRaster.minY != 0 || dstRaster.minX != 0 || dstRaster.minY != 0) {
            return false
        }
        if (srcRaster.sampleModelTranslateX != 0 || srcRaster.sampleModelTranslateY != 0 ||
            dstRaster.sampleModelTranslateX != 0 || dstRaster.sampleModelTranslateY != 0
        ) {
            return false
        }
        if (srcRaster.sampleModel != dstRaster.sampleModel) return false

        val srcBuf = srcRaster.dataBuffer
        val dstBuf = dstRaster.dataBuffer
        if (srcBuf.numBanks != 1 || dstBuf.numBanks != 1) return false
        if (srcBuf.offset != 0 || dstBuf.offset != 0) return false

        return when {
            srcBuf is DataBufferByte && dstBuf is DataBufferByte -> {
                val srcData = srcBuf.data
                val dstData = dstBuf.data
                if (srcData.size != dstData.size) return false
                System.arraycopy(srcData, 0, dstData, 0, srcData.size)
                true
            }
            srcBuf is DataBufferInt && dstBuf is DataBufferInt -> {
                val srcData = srcBuf.data
                val dstData = dstBuf.data
                if (srcData.size != dstData.size) return false
                System.arraycopy(srcData, 0, dstData, 0, srcData.size)
                true
            }
            else -> false
        }
    }

    override fun getAccessibleContext(): AccessibleContext {
        if (accessibleContext == null) {
            accessibleContext = object : AccessibleJComponent() {
                override fun getAccessibleRole(): AccessibleRole = AccessibleRole.CANVAS
            }
        }
        return accessibleContext
    }

    companion object {
        /** 镜像视频视图的无障碍名称（同时供宿主 Compose `SwingPanel` 复用）。 */
        internal const val ACCESSIBLE_NAME = "手机镜像画面"

        /** 镜像视频视图的无障碍交互说明。 */
        internal const val ACCESSIBLE_DESCRIPTION = "可交互的手机投屏显示区域，支持鼠标点击和拖拽操作手机"

        private const val RETICLE_STEP_COARSE = 0.05f
        private const val RETICLE_STEP_FINE = 0.01f
        private const val SWIPE_SPAN = 0.35f
        private const val SWIPE_HALF_SPAN = SWIPE_SPAN / 2f
        private const val SWIPE_MOVE_STEPS = 4
        private const val FOCUS_BORDER_PX = 2
        private const val RETICLE_RADIUS_PX = 8
        private const val RETICLE_ARM_PX = 14
    }
}
