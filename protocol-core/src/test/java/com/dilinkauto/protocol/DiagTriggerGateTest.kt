package com.dilinkauto.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 现场快照的触发判据与 30s 去抖（issue #533，[DiagTriggerGate]）。
 *
 * 时间全部由调用方注入（`nowMs`），单测用「注入时间线」复现现场：
 *  - `STALL ≥ 2000ms` / `STALLED`（车机视频 `VideoDecoder`）；
 *  - `Control frame 0x4` 间隙 > 6000ms（手机控制帧，心跳间隔 3s → 漏 ≥ 2 拍 ACK）；
 *  - `CarLog rx > 2000ms`（手机落盘延迟，保留符号）；
 *  - `Jitter queue full` 连续 ≥ 3 帧（车机音频）。
 * 所有触发共用同一个 30s 去抖窗口：窗口内只采一次，被吞掉的计入 [DiagTriggerGate.suppressed]。
 */
class DiagTriggerGateTest {

    @Test
    fun `STALL 只有达到 2000ms 才触发`() {
        val gate = DiagTriggerGate()
        assertNull("1999ms 不应触发", gate.onStall(1_999L, 1_000L))
        val hit = gate.onStall(2_000L, 2_000L)
        assertNotNull("2000ms 必须触发", hit)
        assertEquals(DiagSnapshot.REASON_STALL, hit!!.reason)
        assertEquals(listOf("gapMs" to "2000"), hit.fields)
    }

    @Test
    fun `STALLED 一律触发并带 gapMs`() {
        val gate = DiagTriggerGate()
        val hit = gate.onStalled(3_000L, 5_000L)
        assertNotNull(hit)
        assertEquals(DiagSnapshot.REASON_STALLED, hit!!.reason)
        assertEquals(listOf("gapMs" to "3000"), hit.fields)
    }

    @Test
    fun `30s 内只采一次 第 30000ms 放行`() {
        val gate = DiagTriggerGate()
        assertNotNull(gate.onStall(2_000L, 100_000L))
        assertNull("1ms 后必须被去抖吞掉", gate.onStall(5_000L, 100_001L))
        assertNull("29_999ms 仍被吞掉", gate.onStalled(5_000L, 129_999L))
        assertEquals(2, gate.suppressed)
        val again = gate.onStalled(5_000L, 130_000L)
        assertNotNull("恰好 30_000ms 放行", again)
        assertEquals(DiagSnapshot.REASON_STALLED, again!!.reason)
        assertEquals("放行后计数不清零，只增不减", 2, gate.suppressed)
    }

    @Test
    fun `控制帧 0x4 间隙超过 6000ms 才触发`() {
        val gate = DiagTriggerGate()
        assertNull("首个 0x4 只建基线", gate.onControlFrame(ControlMsg.HEARTBEAT_ACK, 1_000L))
        assertNull("正常 3s 心跳", gate.onControlFrame(ControlMsg.HEARTBEAT_ACK, 4_000L))
        assertNull("恰好 6000ms 不触发", gate.onControlFrame(ControlMsg.HEARTBEAT_ACK, 10_000L))
        val hit = gate.onControlFrame(ControlMsg.HEARTBEAT_ACK, 16_001L)
        assertNotNull("6001ms 必须触发", hit)
        assertEquals(DiagSnapshot.REASON_CTRL_GAP, hit!!.reason)
        assertEquals(listOf("ctrlGapMs" to "6001"), hit.fields)
        assertNull("触发后基线前移到 16_001ms，紧随其后的 0x4 不重复触发", gate.onControlFrame(ControlMsg.HEARTBEAT_ACK, 16_001L))
    }

    @Test
    fun `非 0x4 控制帧不建基线也不触发`() {
        val gate = DiagTriggerGate()
        assertNull(gate.onControlFrame(ControlMsg.HEARTBEAT_ACK, 1_000L))
        assertNull(gate.onControlFrame(ControlMsg.HEARTBEAT, 20_000L))
        assertNull(gate.onControlFrame(ControlMsg.LAUNCH_APP, 40_000L))
        assertNull("基线仍是 4_000ms，间隙 3_000ms 不触发", gate.onControlFrame(ControlMsg.HEARTBEAT_ACK, 4_000L))
    }

    @Test
    fun `新会话与断连复位 0x4 基线`() {
        val gate = DiagTriggerGate()
        assertNull(gate.onControlFrame(ControlMsg.HEARTBEAT_ACK, 1_000L))
        assertNull(gate.onControlFrame(ControlMsg.HANDSHAKE_REQUEST, 50_000L))
        assertNull("新会话首个 0x4 只建基线，不能把跨会话空档算成停顿", gate.onControlFrame(ControlMsg.HEARTBEAT_ACK, 50_100L))
        assertNull(gate.onControlFrame(ControlMsg.DISCONNECT, 60_000L))
        assertNull("断连后的首个 0x4 同样只建基线", gate.onControlFrame(ControlMsg.HEARTBEAT_ACK, 120_000L))
    }

    @Test
    fun `CarLog rx 超过 2000ms 才触发 负值不触发`() {
        val gate = DiagTriggerGate()
        assertNull("未知延迟（老车机/无基准）不触发", gate.onCarLogRx(null, 1_000L))
        assertNull("负值（时钟采样抖动）不触发", gate.onCarLogRx(-1_500L, 2_000L))
        assertNull("恰好 2000ms 不触发", gate.onCarLogRx(2_000L, 3_000L))
        val hit = gate.onCarLogRx(2_001L, 4_000L)
        assertNotNull("2001ms 必须触发", hit)
        assertEquals(DiagSnapshot.REASON_CARLOG_RX, hit!!.reason)
        assertEquals(listOf("rxMs" to "2001"), hit.fields)
    }

    @Test
    fun `jitter 连续丢 3 帧才触发 中间成功入队清零`() {
        val gate = DiagTriggerGate()
        assertNull(gate.onJitterEnqueue(1, 1_000L))
        assertNull(gate.onJitterEnqueue(1, 2_000L))
        assertNull("成功入队（dropped=0）清零连续计数", gate.onJitterEnqueue(0, 3_000L))
        assertNull(gate.onJitterEnqueue(1, 4_000L))
        assertNull(gate.onJitterEnqueue(2, 5_000L))
        val hit = gate.onJitterEnqueue(1, 6_000L)
        assertNotNull("连续第 3 帧被丢必须触发", hit)
        assertEquals(DiagSnapshot.REASON_JITTER_FULL, hit!!.reason)
        assertEquals(listOf("jitterStreak" to "3"), hit.fields)
        assertNull("触发后计数清零，下一帧重新从 1 开始", gate.onJitterEnqueue(1, 7_000L))
    }

    @Test
    fun `五类触发共用同一个 30s 去抖窗口`() {
        val gate = DiagTriggerGate()
        assertNotNull(gate.onCarLogRx(2_001L, 10_000L))
        assertNull(gate.onStall(9_000L, 10_001L))
        assertNull(gate.onStalled(9_000L, 20_000L))
        assertNull(gate.onJitterEnqueue(1, 21_000L))
        assertNull(gate.onJitterEnqueue(1, 22_000L))
        assertNull("连续第 3 帧命中但仍在 30s 窗口内，必须被吞掉", gate.onJitterEnqueue(1, 23_000L))
        assertNull("首个 0x4 只建基线", gate.onControlFrame(ControlMsg.HEARTBEAT_ACK, 11_000L))
        assertNull("0x4 间隙命中但仍在 30s 窗口内", gate.onControlFrame(ControlMsg.HEARTBEAT_ACK, 30_000L))
        assertEquals(4, gate.suppressed)
        val hit = gate.onStall(2_000L, 40_000L)
        assertNotNull("距上次采集恰好 30s 放行", hit)
        assertEquals(DiagSnapshot.REASON_STALL, hit!!.reason)
    }
}
