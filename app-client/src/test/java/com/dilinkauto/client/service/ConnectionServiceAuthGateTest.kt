package com.dilinkauto.client.service

import com.dilinkauto.protocol.Channel
import com.dilinkauto.protocol.DataMsg
import com.dilinkauto.protocol.FrameCodec
import com.dilinkauto.protocol.MediaAction
import com.dilinkauto.protocol.MediaActionMessage
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 手机端 [ConnectionService] 对端授权闸门单元测试：
 * 覆盖未授权会话丢弃 `CAR_LOG` / `MEDIA_ACTION` 帧、阻断电池遥测就绪状态、
 * 以及旧会话 ID 不得越权授权新会话。
 */
class ConnectionServiceAuthGateTest {

    @Test
    fun unauthorizedSession_blocksDataFramesAndBatteryTelemetry() {
        val service = ConnectionService()
        val activeId = 101
        service.onSessionAcceptedForTest(activeId)
        assertFalse("新会话在授权前不得处于已授权状态", service.isSessionAuthorized(activeId))
        assertFalse("新会话在授权前不得就绪发送电池遥测", service.isBatteryTelemetryReady())

        // 未授权会话收到 CAR_LOG 和 MEDIA_ACTION 必须直接丢弃且不得抛异常
        service.handleDataFrame(
            frame = FrameCodec.Frame(Channel.DATA, DataMsg.CAR_LOG, "untrusted-log".toByteArray()),
            sessionId = activeId,
        )
        service.handleDataFrame(
            frame = FrameCodec.Frame(
                Channel.DATA,
                DataMsg.MEDIA_ACTION,
                MediaActionMessage(MediaAction.entries.first()).encode(),
            ),
            sessionId = activeId,
        )
        assertFalse("丢弃未授权帧后会话仍应保持未授权", service.isSessionAuthorized(activeId))
    }

    @Test
    fun authorizedSession_enablesGateAndRejectsStaleSessionId() {
        val service = ConnectionService()
        val session1 = 201
        service.onSessionAcceptedForTest(session1)
        service.authorizedSessionId = session1
        assertTrue("当前会话授权后应通过检查", service.isSessionAuthorized(session1))
        assertTrue("活跃会话授权后 isPeerAuthorizedForActiveSession 应为 true", service.isPeerAuthorizedForActiveSession())

        val session2 = 202
        service.onSessionAcceptedForTest(session2)
        assertFalse("新会话开启后，旧会话授权不得延续到新会话", service.isSessionAuthorized(session2))
        assertFalse("新会话未授权时 isPeerAuthorizedForActiveSession 应为 false", service.isPeerAuthorizedForActiveSession())
        assertFalse("新会话未授权时电池遥测不得就绪", service.isBatteryTelemetryReady())
    }
}
