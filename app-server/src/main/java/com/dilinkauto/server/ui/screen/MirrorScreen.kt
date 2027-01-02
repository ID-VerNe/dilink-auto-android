package com.dilinkauto.server.ui.screen

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.dilinkauto.protocol.InputMsg
import com.dilinkauto.protocol.TouchEvent
import com.dilinkauto.server.R
import com.dilinkauto.server.service.CarConnectionService
import kotlin.math.roundToInt

/**
 * Mirror content — SurfaceView for video + touch forwarding.
 *
 * SurfaceView (not TextureView) so the decoder's output goes through a hardware
 * overlay instead of an extra per-frame GL composite pass. On the Adreno 505 the
 * TextureView composite cost (~2-5ms/frame at 1280x800) is a meaningful slice of
 * the 42ms budget at 24fps; SurfaceView bypasses it entirely.
 *
 * Tradeoff: SurfaceView destroys its surface when the view goes INVISIBLE, where
 * TextureView kept it alive. Navigation HOME<->APP toggles `visible`, so
 * surfaceCreated/surfaceDestroyed fire on each switch. The decoder is NOT stopped
 * on surfaceDestroyed — it stays running, and [VideoDecoder.invalidateSurface]
 * gates the render flag off so frames aren't dropped to a destroyed surface.
 * surfaceCreated calls switchSurface (setOutputSurface) to re-attach, restoring
 * rendering with zero keyframe loss. handleDisconnect/shutdown owns the final
 * decoder stop.
 *
 * issue #217：触摸入口刻意不再挂在 SurfaceView 上。INVISIBLE 的 View 不参与命中测试，
 * 把 OnTouchListener 绑在 SurfaceView 上会让 HOME<->APP 切换期间（恰好也是 surface
 * 销毁重建的窗口）整段收不到事件。现在 SurfaceView 与一层透明触摸代理同住
 * FrameLayout：surface 保持原有可见性与生命周期，触摸代理始终接收 MotionEvent；
 * 是否转发由 [MirrorTouchGate] 的状态机判定，一旦在 APP 页按下，MOVE/UP/CANCEL
 * 会继续转发到手势结束。HOME 页的磁贴与控件由 Compose 命中测试优先处理，代理只会
 * 接到它们之间空白区域的按下事件，且不消费。
 *
 * Both surface callbacks are deliberately thin (audit S-M3): they forward to
 * `CarConnectionService.onMirrorSurfaceCreated/Destroyed`, which hand the work
 * to a service-side single-thread executor — MediaCodec create/configure must
 * not run on the main thread that delivers these callbacks.
 *
 * The persistent nav bar is a sibling (not overlapping) this composable in both
 * landscape and portrait layouts (MainActivity CarShell), so SurfaceView's
 * default z-order — surface below the window hierarchy — renders the nav bar
 * above the video correctly.
 */
/** 供单测统计 [MirrorContent] 实际应用可见性变更次数的探针；生产环境恒为 null。 */
internal val LocalMirrorUpdateProbe = staticCompositionLocalOf<((Boolean) -> Unit)?> { null }

/**
 * 计算按虚拟显示原生宽高比居中缩放后的最大画面尺寸（px），保证分屏镜像等比加黑边不拉伸。
 */
internal fun computeFittedMirrorSize(
    containerWidth: Int,
    containerHeight: Int,
    vdWidth: Int,
    vdHeight: Int,
): Pair<Int, Int> = when {
    containerWidth <= 0 || containerHeight <= 0 -> 0 to 0
    vdWidth <= 0 || vdHeight <= 0 -> containerWidth to containerHeight
    else -> {
        val widthConstrainedHeight = (containerWidth.toLong() * vdHeight.toDouble() / vdWidth.toDouble()).roundToInt()
        if (widthConstrainedHeight <= containerHeight) {
            containerWidth to widthConstrainedHeight.coerceAtLeast(1)
        } else {
            val heightConstrainedWidth =
                (containerHeight.toLong() * vdWidth.toDouble() / vdHeight.toDouble()).roundToInt()
            heightConstrainedWidth.coerceIn(1, containerWidth) to containerHeight
        }
    }
}

@Composable
internal fun MirrorContent(
    service: CarConnectionService,
    textInputHolder: TextInputUiHolder,
    visible: Boolean = true,
) {
    // update 与触摸回调之间共享的页面状态；两者都在主线程，不需要额外同步。
    val touchState = remember { MirrorTouchState() }
    val updateProbe = LocalMirrorUpdateProbe.current
    val vdSize by service.vdSize.collectAsState()

    Box(Modifier.fillMaxSize()) {
        AndroidView(
            factory = { context -> createMirrorContainer(context, service, touchState) },
            update = { container ->
                container.updateVideoAspect(vdSize.first, vdSize.second)
                // 仅在 visible 实际变化时更新 View/无障碍属性与服务可见性回调，避免父级重组在主线程空转。
                if (container.lastAppliedVisible == visible) return@AndroidView
                container.lastAppliedVisible = visible
                touchState.onAppScreen = visible
                // 仅在镜像页可见时对无障碍服务可见，避免 HOME 页被透明代理抢占 TalkBack 焦点。
                container.touchProxy.updateAccessibility(visible)
                // 只切 SurfaceView 的可见性；容器与透明触摸代理始终在场，触摸链路不断。
                container.surfaceView.visibility = if (visible) View.VISIBLE else View.INVISIBLE
                // 仅在镜像页可见时向读屏器暴露透明触摸代理，避免停在 HOME 页时被无障碍焦点命中。
                container.touchProxy.importantForAccessibility =
                    if (visible) View.IMPORTANT_FOR_ACCESSIBILITY_YES else View.IMPORTANT_FOR_ACCESSIBILITY_NO
                // issue #267：visibility 变化是 surface 创建/销毁的直接触发器，去重后打一条，
                // 用于和 `[Screen]` 切页、`[FirstFrame] decor first draw` 对齐。
                if (com.dilinkauto.server.BuildConfig.DEBUG) {
                    service.carLogSend(
                        "[Trace] t=${android.os.SystemClock.uptimeMillis()} " +
                            "[SurfaceView] visibility=${if (visible) "VISIBLE" else "INVISIBLE"}",
                    )
                }
                // issue #229：把壳层页面状态上报给 service —— 首连等 Surface 期间
                // `waiting for surface` 日志才能带上「镜像页是否可见」这一真正归因
                // （用户停在 HOME 磁贴页没点应用，SurfaceView INVISIBLE → surface 永不创建）。
                service.onMirrorScreenVisibilityChanged(visible)
                updateProbe?.invoke(visible)
            },
            modifier = Modifier
                .fillMaxSize(),
        )
        // issue #337：车机文本输入条浮层（仅 READY 时可用）；入口已迁入
        // 持久导航栏（issue #341），浮层只渲染底部输入条，不改变触摸代理命中逻辑。
        CarTextInputOverlay(
            service = service,
            visible = visible,
            textInputHolder = textInputHolder,
        )
    }
}

/**
 * update 与触摸回调之间共享的页面状态。
 *
 * `onAppScreen` 由 [AndroidView] 的 update 写入（APP 页为 true），触摸回调只读；
 * 两者都在主线程，不需要额外同步。
 */
private class MirrorTouchState {
    var onAppScreen: Boolean = false
}

/** 镜像容器：直接持有 SurfaceView 与触摸代理引用，按原生视频宽高比居中加黑边布局。 */
private class MirrorContainer(
    context: Context,
    val surfaceView: SurfaceView,
    val touchProxy: MirrorTouchProxy,
) : FrameLayout(context) {

    /** 上一次已应用到子 View、无障碍与日志的可见性，避免相同 visible 重组重复执行 update。 */
    var lastAppliedVisible: Boolean? = null

    private var videoWidth: Int = 0
    private var videoHeight: Int = 0

    init {
        setBackgroundColor(Color.BLACK)
        contentDescription = context.getString(R.string.mirror_display_a11y)
        // 容器本身不作为独立无障碍焦点节点，交互焦点由 [touchProxy] 承载。
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(
            surfaceView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            ),
        )
        addView(
            touchProxy,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            ),
        )
    }

    /** 更新虚拟显示原生分辨率，驱动等比居中黑边重新测量。 */
    fun updateVideoAspect(width: Int, height: Int) {
        if (videoWidth == width && videoHeight == height) return
        videoWidth = width
        videoHeight = height
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val containerWidth = MeasureSpec.getSize(widthMeasureSpec)
        val containerHeight = MeasureSpec.getSize(heightMeasureSpec)
        val (fittedWidth, fittedHeight) = computeFittedMirrorSize(
            containerWidth = containerWidth,
            containerHeight = containerHeight,
            vdWidth = videoWidth,
            vdHeight = videoHeight,
        )
        val childWidthSpec = MeasureSpec.makeMeasureSpec(fittedWidth, MeasureSpec.EXACTLY)
        val childHeightSpec = MeasureSpec.makeMeasureSpec(fittedHeight, MeasureSpec.EXACTLY)
        surfaceView.measure(childWidthSpec, childHeightSpec)
        touchProxy.measure(childWidthSpec, childHeightSpec)
        setMeasuredDimension(containerWidth, containerHeight)
    }
}

/** 透明触摸代理：接收手势交给 [MirrorTouchGate]，并在失焦/脱离窗口时复位会话。 */
private class MirrorTouchProxy(
    context: Context,
    private val gate: MirrorTouchGate,
    private val service: CarConnectionService,
    private val touchState: MirrorTouchState,
) : View(context) {

    init {
        contentDescription = context.getString(R.string.mirror_display_a11y)
        // 初始状态遵循当前页面：非镜像页关闭无障碍可见性，防止 TalkBack 焦点卡在透明层。
        updateAccessibility(touchState.onAppScreen)
        ViewCompat.setAccessibilityDelegate(
            this,
            object : AccessibilityDelegateCompat() {
                override fun onInitializeAccessibilityNodeInfo(
                    host: View,
                    info: AccessibilityNodeInfoCompat,
                ) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    if (touchState.onAppScreen) {
                        info.contentDescription = context.getString(R.string.mirror_touch_surface_desc)
                        info.roleDescription = context.getString(R.string.mirror_touch_surface_role)
                        info.className = View::class.java.name
                        info.isClickable = true
                    }
                }
            },
        )
    }

    /** 随镜像页可见性切换无障碍重要度，确保仅在 APP 镜像页暴露给 TalkBack。 */
    fun updateAccessibility(onAppScreen: Boolean) {
        importantForAccessibility = if (onAppScreen) {
            IMPORTANT_FOR_ACCESSIBILITY_YES
        } else {
            IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        contentDescription = if (onAppScreen) {
            context.getString(R.string.mirror_touch_surface_desc)
        } else {
            null
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!gate.shouldForward(event.actionMasked, touchState.onAppScreen)) {
            // 不接管这次手势，返回 false 不消费。HOME 页的磁贴/滚动/搜索框由
            // Compose 命中测试优先处理，事件不会到达代理；代理只会接到这些控件
            // 之间空白区域的按下事件，此时同样保持不消费。
            return false
        }
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            performClick()
        }
        return forwardTouch(this, event, service)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        // 失焦后不会再有 ACTION_UP/CANCEL 送达，主动结束会话，
        // 否则下一次 APP 页按下会在手机侧多出一个未配对的 DOWN。
        if (!hasWindowFocus) gate.reset()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        gate.reset()
    }
}

private fun createMirrorContainer(
    context: Context,
    service: CarConnectionService,
    touchState: MirrorTouchState,
): MirrorContainer {
    val surfaceView = SurfaceView(context).apply {
        contentDescription = context.getString(R.string.mirror_display_a11y)
        // SurfaceView 只负责视频画面渲染，交互无障碍焦点由上层 MirrorTouchProxy 承担，
        // 标记为非重要节点避免读屏器重复播报两个重叠视图。
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        // issue #267：View attach 与 surface 回调的主线程即时时间。现有
        // `[MirrorScreen] SurfaceView surface created` 在 decoderExecutor 上异步打，
        // 不能代表回调真正发生的时刻；这里补一条同步打点，用于和
        // `[Screen] HOME->APP`、`[FirstFrame] decor first draw` 排序。
        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                if (com.dilinkauto.server.BuildConfig.DEBUG) {
                    service.carLogSend("[Trace] t=${android.os.SystemClock.uptimeMillis()} [SurfaceView] attached")
                }
            }

            override fun onViewDetachedFromWindow(v: View) {
                if (com.dilinkauto.server.BuildConfig.DEBUG) {
                    service.carLogSend("[Trace] t=${android.os.SystemClock.uptimeMillis()} [SurfaceView] detached")
                }
            }
        })
        holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                // Deliberately thin (audit S-M3): the callback fires on the
                // main thread and MediaCodec create/configure is expensive
                // enough to be visible as jank on the 8x A53 head unit.
                // The service hands the Surface to its single decoder
                // thread, which owns start/switchSurface.
                if (com.dilinkauto.server.BuildConfig.DEBUG) {
                    service.carLogSend("[Trace] t=${android.os.SystemClock.uptimeMillis()} [SurfaceView] surfaceCreated")
                }
                service.onMirrorSurfaceCreated(holder.surface)
            }

            override fun surfaceChanged(
                holder: SurfaceHolder,
                format: Int,
                width: Int,
                height: Int,
            ) {
                // No-op — the decoder renders at fixed vdWidth x vdHeight;
                // the SurfaceView scales the buffer to the view size.
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                // Surface is gone (view went INVISIBLE or activity teardown).
                // Do NOT stop the decoder — navigation between HOME and APP
                // toggles visibility, and stopping/restarting the codec would
                // drop the keyframe cache and require a fresh IDR. Just gate
                // the render flag off; surfaceCreated will re-attach a new
                // surface via setOutputSurface.
                if (com.dilinkauto.server.BuildConfig.DEBUG) {
                    service.carLogSend("[Trace] t=${android.os.SystemClock.uptimeMillis()} [SurfaceView] surfaceDestroyed")
                }
                service.onMirrorSurfaceDestroyed()
            }
        })
    }

    // issue #217：透明触摸代理，始终覆盖在 SurfaceView 之上。SurfaceView 因切页变
    // INVISIBLE 时它仍然接收 MotionEvent，因此 surface 重建期间触摸也不会断。
    val gate = MirrorTouchGate()
    val touchProxy = MirrorTouchProxy(context, gate, service, touchState)

    return MirrorContainer(context, surfaceView, touchProxy)
}

/**
 * 把 View 层的 MotionEvent 归一化后交给 [CarConnectionService]。
 * 返回 true 表示已消费；未知 action 返回 false，不吞事件。
 */
private fun buildTouchEvent(
    action: Byte,
    event: MotionEvent,
    idx: Int,
    view: View,
): TouchEvent = TouchEvent(
    action = action,
    pointerId = event.getPointerId(idx),
    x = event.getX(idx) / view.width,
    y = event.getY(idx) / view.height,
    pressure = event.getPressure(idx),
    timestamp = event.eventTime,
)

private fun forwardTouch(
    view: View,
    event: MotionEvent,
    service: CarConnectionService,
): Boolean {
    if (view.width <= 0 || view.height <= 0) return false
    return when (event.actionMasked) {
        MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
            service.sendTouchEvent(buildTouchEvent(InputMsg.TOUCH_DOWN, event, event.actionIndex, view))
            true
        }
        MotionEvent.ACTION_MOVE -> {
            // Batch ALL active pointers into one message (reduces syscalls for multi-touch)
            val pointers = (0 until event.pointerCount).map { i ->
                buildTouchEvent(InputMsg.TOUCH_MOVE, event, i, view)
            }
            service.sendTouchBatch(pointers)
            true
        }
        MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
            service.sendTouchEvent(buildTouchEvent(InputMsg.TOUCH_UP, event, event.actionIndex, view))
            true
        }
        MotionEvent.ACTION_CANCEL -> {
            // 手势取消：发送单条 TOUCH_CANCEL，由手机端注入 ACTION_CANCEL 并清空活跃指针，避免误触发点击
            val hasPointer = event.pointerCount > 0
            val idx = if (hasPointer) event.actionIndex.coerceIn(0, event.pointerCount - 1) else 0
            service.sendTouchEvent(
                TouchEvent(
                    action = InputMsg.TOUCH_CANCEL,
                    pointerId = if (hasPointer) event.getPointerId(idx) else 0,
                    x = if (hasPointer) event.getX(idx) / view.width else 0f,
                    y = if (hasPointer) event.getY(idx) / view.height else 0f,
                    pressure = 0f,
                    timestamp = event.eventTime,
                ),
            )
            true
        }
        else -> false
    }
}
