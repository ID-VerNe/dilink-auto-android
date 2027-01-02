package com.dilinkauto.client.service

import com.dilinkauto.protocol.testing.RepoSourceLoader
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 源码级钉子（issue #529）：手机侧显露必须接入 30s 自动重新遮罩，且显式隐藏/离开
 * STREAMING/会话清理要取消定时并复位策略（墓碑：防止再出现 `hidden=false (phone_action)`
 * 后长期停在 `#0D1117` 全屏主界面）。
 */
class PhoneScreenRevealWiringTest {

    private val source = RepoSourceLoader.readText(
        "app-client/src/main/java/com/dilinkauto/client/service/ConnectionService.kt",
    )

    @Test
    fun `phone_action reveal schedules auto rehide and timeout writes reveal_timeout`() {
        val stateWriter = source.substringAfter("private fun setPhoneScreenHiddenState(")
            .substringBefore("private fun schedulePhoneScreenRevealAutoHide")
        assertTrue(
            "只有 phone_action 显露才启动自动重新遮罩",
            stateWriter.contains("\"phone_action\"") &&
                stateWriter.contains("schedulePhoneScreenRevealAutoHide()"),
        )
        assertTrue(
            "显式隐藏 / 车机接管 / 非 STREAMING 必须取消定时并复位",
            stateWriter.contains("cancelPhoneScreenRevealAutoHide()"),
        )
        val scheduler = source.substringAfter("private fun schedulePhoneScreenRevealAutoHide()")
            .substringBefore("private fun cancelPhoneScreenRevealAutoHide")
        assertTrue(
            "调度必须用策略默认 30s 超时并写 reveal_timeout 原因",
            scheduler.contains("delay(PhoneScreenRevealPolicy.DEFAULT_REVEAL_AUTO_HIDE_MS)") &&
                scheduler.contains("reason = \"reveal_timeout\"") &&
                scheduler.contains("phoneScreenRevealPolicy.shouldAutoHide("),
        )
        assertTrue(
            "超时前必须复核仍在 STREAMING 且仍为显露态",
            scheduler.contains("_serviceState.value == State.STREAMING") &&
                scheduler.contains("!_phoneScreenHidden.value"),
        )
    }

    @Test
    fun `session teardown cancels pending reveal auto hide`() {
        for (fn in listOf("private fun cleanupSession(", "private fun stopEverything(")) {
            val body = source.substringAfter(fn).take(2_500)
            assertTrue(
                "$fn 必须取消自动重新遮罩定时器，避免跨会话残留",
                body.contains("cancelPhoneScreenRevealAutoHide()"),
            )
        }
    }

    @Test
    fun `timing adjustable controls and user activity reset are wired end to end`() {
        assertTrue(
            "ConnectionService 必须读取 AppPrefs.PHONE_SCREEN_AUTO_HIDE",
            source.contains("AppPrefs.PHONE_SCREEN_AUTO_HIDE"),
        )
        assertTrue(
            "ConnectionService 必须接入用户活动重置、本次保持显示与设置变更动作",
            source.contains("ACTION_PHONE_SCREEN_USER_ACTIVITY") &&
                source.contains("ACTION_HOLD_PHONE_SCREEN_VISIBLE") &&
                source.contains("ACTION_PHONE_SCREEN_AUTO_HIDE_CHANGED") &&
                source.contains("reschedulePhoneScreenRevealAutoHide()") &&
                source.contains("holdPhoneScreenVisibleInternal()") &&
                source.contains("onPhoneScreenAutoHidePrefChanged("),
        )

        val mainActivitySource = RepoSourceLoader.readText(
            "app-client/src/main/java/com/dilinkauto/client/MainActivity.kt",
        )
        assertTrue(
            "MainActivity 必须通过 onUserInteraction 节流上报用户活动并使用分层 MaskedUnderlyingLayer 保留页面状态",
            mainActivitySource.contains("override fun onUserInteraction()") &&
                mainActivitySource.contains("ConnectionService.notifyPhoneScreenUserActivity(") &&
                mainActivitySource.contains("MaskedUnderlyingLayer(masked = masked)"),
        )
    }

    @Test
    fun `notification wires contentIntent, streaming-gated toggle action, and synced manual copy refreshes`() {
        val notifierBlock = source.substringAfter("private val notifier:")
            .substringBefore("override fun onBind(")
        assertTrue(
            "ConnectionService 通知必须挂载 MainActivity 的 contentIntent",
            notifierBlock.contains(
                "contentIntent = ForegroundNotifier.activityContentIntent(MainActivity::class.java)",
            ),
        )
        assertTrue(
            "ConnectionService 通知动作必须在非 STREAMING 状态返回 null",
            notifierBlock.contains("_serviceState.value != State.STREAMING"),
        )

        val holdFn = source.substringAfter("private fun holdPhoneScreenVisibleInternal()")
            .substringBefore("private fun onPhoneScreenAutoHidePrefChanged(")
        assertTrue(
            "holdPhoneScreenVisibleInternal 必须同步刷新前台通知文案",
            holdFn.contains("updateNotification(") && holdFn.contains("streamingNotificationMessageRes("),
        )

        val prefFn = source.substringAfter("private fun onPhoneScreenAutoHidePrefChanged(")
            .substringBefore("private fun launchPhoneScreenRevealAutoHideTimer(")
        assertTrue(
            "onPhoneScreenAutoHidePrefChanged 必须同步刷新前台通知文案",
            prefFn.contains("updateNotification(") && prefFn.contains("streamingNotificationMessageRes("),
        )
    }
}
