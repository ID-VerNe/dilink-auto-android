package com.dilinkauto.client.service

import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.dilinkauto.client.MainActivity
import com.dilinkauto.client.R
import com.dilinkauto.protocol.ForegroundNotifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 验证 [ForegroundNotifier] 的可选 `contentIntent` 与可空 `extraActions` 过滤逻辑，
 * 确保车机端零额外动作/无正文跳转的行为不变，且手机端按会话状态动态显隐屏幕遮罩按钮。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class ForegroundNotifierTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `omitting contentIntent and extraActions matches car service baseline`() {
        val notifier = ForegroundNotifier(
            context = context,
            channelId = "test_channel",
            notificationId = 1,
            wakeLockTag = "DiLinkAuto::Test",
            title = "DiLink Auto",
            text = { ctx, res -> ctx.getString(res) },
        )

        val notification = notifier.buildNotification(R.string.notification_waiting)

        assertNull(notification.contentIntent)
        assertEquals(0, notification.actions?.size ?: 0)
    }

    @Test
    fun `contentIntent attaches MainActivity launch pending intent and skips null extraActions`() {
        var streaming = false
        var phoneScreenHidden = true
        val notifier = buildPhoneNotifier(
            isStreaming = { streaming },
            isPhoneScreenHidden = { phoneScreenHidden },
        )

        // WAITING / CONNECTED：仅保留 Stop 按钮，正文点击可打开 MainActivity
        val waitingNotification = notifier.buildNotification(R.string.notification_waiting)
        assertNotNull(waitingNotification.contentIntent)
        assertEquals(
            MainActivity::class.java.name,
            shadowOf(waitingNotification.contentIntent).savedIntent.component?.className,
        )
        assertEquals(1, waitingNotification.actions.size)
        assertEquals(
            context.getString(R.string.notification_action_stop),
            waitingNotification.actions[0].title,
        )

        // STREAMING + hidden：展示 Stop + Show phone screen
        streaming = true
        phoneScreenHidden = true
        val streamingHidden = notifier.buildNotification(R.string.notification_streaming_hidden)
        assertEquals(2, streamingHidden.actions.size)
        assertEquals(
            context.getString(R.string.notification_action_show_screen),
            streamingHidden.actions[1].title,
        )

        // STREAMING + shown：切换为 Stop + Hide phone screen
        phoneScreenHidden = false
        val streamingShown = notifier.buildNotification(R.string.notification_streaming_shown_manual)
        assertEquals(2, streamingShown.actions.size)
        assertEquals(
            context.getString(R.string.notification_action_hide_screen),
            streamingShown.actions[1].title,
        )
    }

    private fun buildPhoneNotifier(
        isStreaming: () -> Boolean,
        isPhoneScreenHidden: () -> Boolean,
    ): ForegroundNotifier = ForegroundNotifier(
        context = context,
        channelId = "test_channel",
        notificationId = 1,
        wakeLockTag = "DiLinkAuto::Test",
        title = "DiLink Auto",
        text = { ctx, res -> ctx.getString(res) },
        extraAction = ForegroundNotifier.stopAction(
            iconRes = android.R.drawable.ic_media_pause,
            label = context.getString(R.string.notification_action_stop),
            serviceClass = ConnectionService::class.java,
            action = ConnectionService.ACTION_STOP,
        ),
        extraActions = listOf({ ctx ->
            if (!isStreaming()) {
                null
            } else {
                val hidden = isPhoneScreenHidden()
                ForegroundNotifier.activityAction(
                    iconRes = android.R.drawable.ic_menu_view,
                    label = ctx.getString(
                        if (hidden) {
                            R.string.notification_action_show_screen
                        } else {
                            R.string.notification_action_hide_screen
                        },
                    ),
                    activityClass = MainActivity::class.java,
                    action = if (hidden) {
                        MainActivity.ACTION_SHOW_PHONE_SCREEN
                    } else {
                        MainActivity.ACTION_HIDE_PHONE_SCREEN
                    },
                )(ctx)
            }
        }),
        contentIntent = ForegroundNotifier.activityContentIntent(MainActivity::class.java),
    )

    @Test
    fun `multiple nullable extraActions preserve only non-null entries in order`() {
        val notifier = ForegroundNotifier(
            context = context,
            channelId = "test_channel",
            notificationId = 1,
            wakeLockTag = "DiLinkAuto::Test",
            title = "DiLink Auto",
            text = { ctx, res -> ctx.getString(res) },
            extraActions = listOf(
                { null },
                { NotificationCompat.Action.Builder(0, "First", null).build() },
                { null },
                { NotificationCompat.Action.Builder(0, "Second", null).build() },
            ),
        )

        val notification = notifier.buildNotification(R.string.notification_waiting)

        assertEquals(listOf("First", "Second"), notification.actions.map { it.title })
    }
}
