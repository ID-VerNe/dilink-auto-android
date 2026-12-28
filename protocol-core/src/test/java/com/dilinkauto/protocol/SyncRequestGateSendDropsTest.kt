package com.dilinkauto.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * issue #534 的闸门规则钉子：`sendDrops` 来源的 IDR 请求降权与合并（候选 A + D）。
 *
 * 现场（issue #534，长会话 3h10m 三次 6–13s 冻结）：丢帧本身是拥塞的产物，旧实现
 * `GlPipeline.kt:329-332` 每拍 `stats.dropped > 0` 就 `requestSyncFrameThrottled("sendDrops")`，
 * 与车机显式 `car request` 共用 [SyncRequestGate] 的 1000ms/2 窗口（`VideoConfig.kt:106/119`）。
 * session #9 共 372 条 `IDR request throttled`：sendDrops 367 / car request 3 / bitrate drop 2；
 * 偶发放行的 sendDrops IDR 又在 q=8 时生成 26–94KB 关键帧驱逐 P 帧 → 继续丢帧继续要 IDR。
 *
 * 规则（[SyncRequestGate.tryAcquireSendDrops]）：
 *  1. 拥塞期（发送队列未排空 `queued > 0`）不发；
 *  2. 距最近一次**任意来源**授予不足一个窗口（1000ms）不发 —— 合并到至多 1 个窗口 1 次；
 *  3. 授予只记在 `sendDropsGrantsMs`，不写 `grantsMs`，不占 car request / bitrate drop 的名额（D）。
 *
 * 既有 `tryAcquire(nowMs)` 的 1000ms/2 语义不变（车机端共用，issue #75 / #163）。
 */
class SyncRequestGateSendDropsTest {

    @Test
    fun `shared window semantics for car request and bitrate drop stay unchanged`() {
        val gate = SyncRequestGate()
        assertEquals(1000L, gate.windowMs)
        assertEquals(2, gate.maxPerWindow)
        assertEquals(emptyList<Long>(), gate.sendDropsGrantsMs)
        val afterTwo = gate.tryAcquire(0L)!!.tryAcquire(300L)!!
        assertNull("窗口内第 3 次 car request 仍须拒绝（issue #163 语义不变）", afterTwo.tryAcquire(400L))
        assertNotNull("t=1000ms 滑出窗口后恢复放行", afterTwo.tryAcquire(1000L))
    }

    @Test
    fun `sendDrops is refused while the send queue has backlog`() {
        val gate = SyncRequestGate()
        assertNull("q=8（事件 B 现场的满载队列）不得发 sendDrops IDR", gate.tryAcquireSendDrops(0L, queued = 8))
        assertNull("q=1 仍属拥塞期，不得发", gate.tryAcquireSendDrops(0L, queued = 1))
        assertNotNull("q=0 队列已排空，可以补一次", gate.tryAcquireSendDrops(0L, queued = 0))
    }

    @Test
    fun `sendDrops is coalesced to one grant per window`() {
        val afterFirst = SyncRequestGate().tryAcquireSendDrops(0L, queued = 0)
        assertNotNull(afterFirst)
        for (t in listOf(1L, 50L, 500L, 999L)) {
            assertNull(
                "t=${t}ms 距上次授予不足一个窗口，sendDrops 必须合并等待",
                afterFirst!!.tryAcquireSendDrops(t, queued = 0),
            )
        }
        assertNotNull("t=1000ms 满一个窗口，恢复一次", afterFirst!!.tryAcquireSendDrops(1000L, queued = 0))
    }

    @Test
    fun `sendDrops waits a full window after any shared grant`() {
        // 0 / 300ms 共享窗口（car request / bitrate drop）已授予两次；sendDrops 必须等最近一次
        // 授予（300ms）满一个窗口，而不是等 0ms 那条过期。
        val gate = SyncRequestGate().tryAcquire(0L)!!.tryAcquire(300L)!!
        assertNull("305ms：距 300ms 的 car 授予仅 5ms，拥塞/恢复期不得叠加 sendDrops IDR", gate.tryAcquireSendDrops(305L, queued = 0))
        assertNull("1299ms：距 300ms 仍差 1ms 满窗口", gate.tryAcquireSendDrops(1299L, queued = 0))
        assertNotNull("1300ms：距最近一次任意授予满 1000ms，放行", gate.tryAcquireSendDrops(1300L, queued = 0))
    }

    @Test
    fun `sendDrops grant neither consumes nor resets the shared car request window`() {
        val base = SyncRequestGate().tryAcquire(0L)!!.tryAcquire(300L)!!
        val afterSendDrops = base.tryAcquireSendDrops(1400L, queued = 0)
        assertNotNull(afterSendDrops)
        // 分开计数：sendDrops 的授予不写进 grantsMs，只进自己的 sendDropsGrantsMs。
        assertEquals("共享窗口（car request / bitrate drop）记录不得被 sendDrops 改动", listOf(0L, 300L), afterSendDrops!!.grantsMs)
        assertEquals(listOf(1400L), afterSendDrops.sendDropsGrantsMs)
        // 紧接着的两次 car request 必须能用满共享窗口的 2 个名额（旧实现在这里第 2 次被吞）。
        val car1 = afterSendDrops.tryAcquire(1450L)
        assertNotNull("sendDrops 授予后的第 1 个 car request 必须放行", car1)
        val car2 = car1!!.tryAcquire(1500L)
        assertNotNull("sendDrops 授予不得占用 car request 名额：第 2 个 car request 仍须放行", car2)
        assertNull("共享窗口自身仍限 2 次：第 3 个 car request（1600ms）拒绝", car2!!.tryAcquire(1600L))
    }

    @Test
    fun `event B timeline suppresses congested sendDrops and lets car requests through`() {
        // 事件 B（20:13:37–20:13:49）：q=8 拥塞期 0..1000ms 每 50ms 一拍 sendDrops；
        // 车机分别在 +400ms / +600ms 发 car request（参考链断裂补帧）。
        var gate = SyncRequestGate()
        val sendDropsGrants = mutableListOf<Long>()
        val carGrants = mutableListOf<Long>()
        for (t in 0L..1000L step 50L) {
            val nextDrop = gate.tryAcquireSendDrops(t, queued = 8)
            if (nextDrop != null) {
                gate = nextDrop
                sendDropsGrants.add(t)
            }
            if (t == 400L || t == 600L) {
                val nextCar = gate.tryAcquire(t)
                if (nextCar != null) {
                    gate = nextCar
                    carGrants.add(t)
                }
            }
        }
        assertEquals("拥塞期 sendDrops 不得授予任何一次", emptyList<Long>(), sendDropsGrants)
        assertEquals("车机显式 car request 两次都必须放行", listOf(400L, 600L), carGrants)
    }

    @Test
    fun `drained queue after a car grant still waits one full window before sendDrops`() {
        // 拥塞期丢帧后车机在 300ms 拿到 IDR；队列 1200ms 排空时距 300ms 仅 900ms，仍须等满窗口。
        val afterCar = SyncRequestGate().tryAcquire(300L)!!
        assertNull(
            "1200ms：距 300ms 的 car 授予仅 900ms，不得立刻再补 sendDrops IDR",
            afterCar.tryAcquireSendDrops(1200L, queued = 0),
        )
        assertNotNull("1300ms：距 300ms 满 1000ms，放行一次", afterCar.tryAcquireSendDrops(1300L, queued = 0))
    }
}
