package com.dilinkauto.client.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * issue #538-b：会话收尾闸门的代际状态机（纯逻辑）。
 *
 * 现场（`client.log:36341-36345`、`:257`）：同代际 `cleanupSession: tearing down session #10`
 * 连打两次（第二次走 `empty session — skip physical display restore`），中间夹
 * `cleanupSession: stale session #0 (active #10) — skipping`；另见 `stale session #0 (active #7)`。
 * 这里钉住闸门的全部出口：0 哨兵静默、同代际至多一次、旧代际 STALE、迟到失败分类。
 */
class SessionCleanupGateTest {

    @Test
    fun `zero sentinel is a silent no-op and does not consume the guard`() {
        val gate = SessionCleanupGate()
        gate.onSessionAccepted(10)

        assertEquals(
            "监听循环未 accept 就被取消时传的 0 哨兵不得进入代际比较（现场 stale session #0 噪声的根因）",
            CleanupDecision.NO_SESSION,
            gate.tryBeginCleanup(0),
        )
        assertEquals("0 哨兵不得改动活跃代际", 10, gate.activeSessionId)
        assertEquals("0 哨兵不得占用护栏：本代际仍可正常收尾", CleanupDecision.RUN, gate.tryBeginCleanup(10))
    }

    @Test
    fun `same generation tears down at most once`() {
        val gate = SessionCleanupGate()
        gate.onSessionAccepted(10)

        assertEquals(CleanupDecision.RUN, gate.tryBeginCleanup(10))
        assertEquals(
            "同一代际第二次收尾必须幂等跳过（消除第二条 tearing down session #N + empty session）",
            CleanupDecision.ALREADY_CLEANED,
            gate.tryBeginCleanup(10),
        )
        assertEquals("收尾后活跃代际清零，进入无会话态", 0, gate.activeSessionId)
        assertEquals(10, gate.lastCleanedSessionId)
    }

    @Test
    fun `incident sequence 10 then zero then stop produces a single teardown`() {
        val gate = SessionCleanupGate()
        gate.onSessionAccepted(10)

        assertEquals("第一条 tearing down session #10", CleanupDecision.RUN, gate.tryBeginCleanup(10))
        assertEquals("残余监听循环 finally 的 0 哨兵静默", CleanupDecision.NO_SESSION, gate.tryBeginCleanup(0))
        assertEquals("stopEverything 再次收尾幂等跳过", CleanupDecision.ALREADY_CLEANED, gate.tryBeginCleanup(10))
    }

    @Test
    fun `no-session cleanup while waiting is silent and leaves gate closed`() {
        val gate = SessionCleanupGate()

        assertEquals(
            "WAITING/IDLE 下的无参清理（active=0）静默无操作",
            CleanupDecision.NO_SESSION,
            gate.tryBeginCleanup(0),
        )
        assertEquals("无会话时不得写收尾记录", 0, gate.lastCleanedSessionId)
        assertFalse("无会话时任何迟到失败都不算已清理", gate.wasCleaned(1))
    }

    @Test
    fun `new generation opens the gate again and older generation becomes stale`() {
        val gate = SessionCleanupGate()
        gate.onSessionAccepted(7)
        assertEquals(CleanupDecision.RUN, gate.tryBeginCleanup(7))

        gate.onSessionAccepted(10)
        assertEquals("新代际重新开闸", CleanupDecision.RUN, gate.tryBeginCleanup(10))
        assertEquals("更早的代际迟到收尾判 STALE", CleanupDecision.STALE, gate.tryBeginCleanup(7))
    }

    @Test
    fun `stale old generation while newer is active is rejected`() {
        val gate = SessionCleanupGate()
        gate.onSessionAccepted(7)
        gate.onSessionAccepted(8)

        assertEquals("被新代际顶掉的旧代际迟到收尾判 STALE", CleanupDecision.STALE, gate.tryBeginCleanup(7))
        assertEquals("旧代际不得碰新代际的活跃状态", 8, gate.activeSessionId)
        assertEquals("新代际仍可正常收尾", CleanupDecision.RUN, gate.tryBeginCleanup(8))
    }

    @Test
    fun `late handshake failure distinguishes active cleaned and stale sessions`() {
        val gate = SessionCleanupGate()
        assertFalse("从未登记的代际不活跃", gate.isActive(7))

        gate.onSessionAccepted(7)
        assertTrue(gate.isActive(7))
        assertFalse(gate.isActive(6))
        assertFalse(gate.wasCleaned(7))

        assertEquals(CleanupDecision.RUN, gate.tryBeginCleanup(7))
        assertFalse("收尾后不再活跃", gate.isActive(7))
        assertTrue("收尾后迟到失败按已清理静默", gate.wasCleaned(7))
        assertFalse("更早的未知代际不算已清理", gate.wasCleaned(5))
    }

    @Test
    fun `non-positive session accepts are ignored`() {
        val gate = SessionCleanupGate()
        gate.onSessionAccepted(0)
        gate.onSessionAccepted(-3)

        assertEquals(0, gate.activeSessionId)
        assertEquals(CleanupDecision.NO_SESSION, gate.tryBeginCleanup(0))
        assertFalse(gate.isActive(0))
        assertFalse(gate.wasCleaned(0))
    }
}
