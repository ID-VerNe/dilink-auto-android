package com.dilinkauto.desktop.ui

import com.dilinkauto.desktop.DesktopApp
import com.dilinkauto.desktop.SessionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [MirrorStateViews] 纯状态推导与文案格式化的单元测试。
 *
 * 重点锁死 AWT z-order 约束（WIN-01）：只有在 `hasSession && STREAMING && firstFrameReceived && selfHealAlert == null`
 * 时才返回 [MirrorSurfaceMode.LIVE_VIDEO] 挂载 `SwingPanel`，其余所有阶段都停在 Compose 卡片，不挂载 `SwingPanel`。
 */
class MirrorStateViewsTest {

    @Test
    fun `无会话或未到首帧时始终停留在 LOADING 不挂载 SwingPanel`() {
        assertEquals(
            MirrorSurfaceMode.LOADING,
            resolveMirrorSurfaceMode(
                hasSession = false,
                state = SessionState.STREAMING,
                firstFrameReceived = true,
                selfHealAlert = null,
            ),
        )

        val preLiveStates = listOf(
            SessionState.IDLE,
            SessionState.CONNECTING,
            SessionState.HANDSHAKING,
            SessionState.WAITING_VD,
        )
        for (state in preLiveStates) {
            assertEquals(
                "阶段 $state 不得挂载 SwingPanel",
                MirrorSurfaceMode.LOADING,
                resolveMirrorSurfaceMode(
                    hasSession = true,
                    state = state,
                    firstFrameReceived = false,
                    selfHealAlert = null,
                ),
            )
        }

        assertEquals(
            "STREAMING 但尚未收到首帧时必须保持 LOADING",
            MirrorSurfaceMode.LOADING,
            resolveMirrorSurfaceMode(
                hasSession = true,
                state = SessionState.STREAMING,
                firstFrameReceived = false,
                selfHealAlert = null,
            ),
        )
    }

    @Test
    fun `仅在 STREAMING 且已收到首帧且无自愈提示时挂载 LIVE_VIDEO`() {
        assertEquals(
            MirrorSurfaceMode.LIVE_VIDEO,
            resolveMirrorSurfaceMode(
                hasSession = true,
                state = SessionState.STREAMING,
                firstFrameReceived = true,
                selfHealAlert = null,
            ),
        )
    }

    @Test
    fun `自愈提示激活时卸载 SwingPanel 并进入 SELF_HEAL_ALERT`() {
        val alert = DesktopApp.SelfHealAlert(
            reason = DesktopApp.SelfHealReason.SUSTAINED_BLACK_SCREEN,
            attemptsExhausted = 2,
        )
        assertEquals(
            MirrorSurfaceMode.SELF_HEAL_ALERT,
            resolveMirrorSurfaceMode(
                hasSession = true,
                state = SessionState.STREAMING,
                firstFrameReceived = true,
                selfHealAlert = alert,
            ),
        )
    }

    @Test
    fun `DISCONNECTED 优先级高于自愈提示并进入 RECOVERY`() {
        val alert = DesktopApp.SelfHealAlert(
            reason = DesktopApp.SelfHealReason.DECODE_STALLED,
            attemptsExhausted = 2,
        )
        assertEquals(
            MirrorSurfaceMode.RECOVERY,
            resolveMirrorSurfaceMode(
                hasSession = true,
                state = SessionState.DISCONNECTED,
                firstFrameReceived = true,
                selfHealAlert = alert,
            ),
        )
    }

    @Test
    fun `连接阶段下标与文案覆盖全部启动阶段`() {
        assertEquals(-1, activeStepIndex(SessionState.IDLE, false))
        assertEquals(0, activeStepIndex(SessionState.CONNECTING, false))
        assertEquals(1, activeStepIndex(SessionState.HANDSHAKING, false))
        assertEquals(2, activeStepIndex(SessionState.WAITING_VD, false))
        assertEquals(3, activeStepIndex(SessionState.STREAMING, false))
        assertEquals(4, activeStepIndex(SessionState.STREAMING, true))
        assertEquals(-1, activeStepIndex(SessionState.DISCONNECTED, false))

        val forbiddenTokens = listOf(
            "(",
            ")",
            "IDLE",
            "CONNECTING",
            "HANDSHAKING",
            "WAITING_VD",
            "FIRST_FRAME",
            "STREAMING",
            "DISCONNECTED",
        )
        val allLabels = SessionState.entries.flatMap { state ->
            listOf(phaseLabel(state, false), phaseLabel(state, true))
        }
        allLabels.forEach { label ->
            assertTrue("阶段文案不应为空", label.isNotBlank())
            forbiddenTokens.forEach { token ->
                assertTrue("阶段文案 '$label' 不得包含原始枚举或括号标记 '$token'", !label.contains(token))
            }
        }
        assertTrue(phaseLabel(SessionState.STREAMING, false).contains("首帧"))
        assertTrue(phaseLabel(SessionState.STREAMING, true).contains("投屏"))
        assertEquals("正在等待手机确认配对", phaseLabel(SessionState.HANDSHAKING, false, awaitingPairing = true))
    }

    @Test
    fun `formatElapsed 正确格式化秒与分秒`() {
        assertEquals("0s", formatElapsed(-5))
        assertEquals("0s", formatElapsed(0))
        assertEquals("9s", formatElapsed(9))
        assertEquals("59s", formatElapsed(59))
        assertEquals("1m 0s", formatElapsed(60))
        assertEquals("14m 22s", formatElapsed(14 * 60 + 22))
    }
}
