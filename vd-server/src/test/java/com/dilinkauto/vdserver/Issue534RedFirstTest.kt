package com.dilinkauto.vdserver

import com.dilinkauto.protocol.SyncRequestGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * issue #534 的红基线（墓碑）：**只依赖基线（f143002a）已存在的 API**，保证在 pristine base 上
 * 可编译、在测试执行阶段真实失败，失败签名与 issue 症状同型：
 *
 *  - 事件 B（20:13:37–20:13:49，`vd-server.log` 20:13:42.729/45.293/50.410 三段 sendDrops
 *    178→240→360→408）期间发送队列 q=8 长时间满载；旧实现 `GlPipeline.kt:329-332` 每拍
 *    `stats.dropped > 0` 就调 `requestSyncFrameThrottled("sendDrops")`，与车机显式
 *    `car request` 共用 `SyncRequestGate` 的 1000ms/2 窗口（`VideoConfig.kt:106/119`），于是
 *    q=8 时 sendDrops 自己每窗口放行 2 次、把 +400ms 的 car request 挤成 throttled；
 *    而放行的 sendDrops IDR 在满队列里生成 26–94KB 关键帧、驱逐 P 帧 → 继续丢帧 → 继续要 IDR。
 *
 * 补丁后的生产者入口是 `SyncRequestGate.tryAcquireSendDrops(nowMs, queued)`（A + D：拥塞期
 * 不发、与 car request 分开计数）。本测试通过反射调用它；基线没有该入口时退回旧行为
 * `tryAcquire(nowMs)`，因此同一份用例在基线上红、打补丁后绿。
 *
 * 时间线取自 issue #534 正文记录的事件 B（无稳定可粘贴复现命令，见 issue 与 plan 追评）。
 */
class Issue534RedFirstTest {

    /**
     * 模拟手机侧 sendDrops 来源的 IDR 请求：
     *  - 补丁后：反射调用 `SyncRequestGate.tryAcquireSendDrops(nowMs, queued)`（拥塞期拒绝、独立计数）；
     *  - 基线（无该入口）：退回旧行为 `tryAcquire(nowMs)` —— 丢帧当拍就抢共享 1000ms/2 窗口。
     */
    private fun sendDropsAcquire(gate: SyncRequestGate, nowMs: Long, queued: Int): SyncRequestGate? {
        val method = runCatching {
            SyncRequestGate::class.java.getMethod(
                "tryAcquireSendDrops",
                Long::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            )
        }.getOrNull()
        if (method == null) return gate.tryAcquire(nowMs)
        return method.invoke(gate, nowMs, queued) as SyncRequestGate?
    }

    /**
     * 事件 B 拥塞期回放：0..1000ms 每 50ms 一拍（20fps），每拍都有 sendDrops 且发送队列 q=8；
     * 车机在 +400ms 经 car request 显式索要 IDR（参考链断裂）。
     *
     * 基线（红）：sendDrops 在 0/50ms 占满窗口 → +400ms car request 被 throttled；
     * 补丁（绿）：q>0 期间 sendDrops 一次都不授予 → car request 放行。
     */
    @Test
    fun `sendDrops during congestion no longer starves car request (event B timeline)`() {
        var gate = SyncRequestGate()
        var sendDropsGrants = 0
        var carGranted = false
        for (t in 0L..1000L step 50L) {
            val nextDrop = sendDropsAcquire(gate, t, queued = 8)
            if (nextDrop != null) {
                gate = nextDrop
                sendDropsGrants++
            }
            if (t == 400L) {
                val nextCar = gate.tryAcquire(t)
                if (nextCar != null) {
                    gate = nextCar
                    carGranted = true
                }
            }
        }
        assertTrue(
            "q=8 拥塞期车机显式 car request（+400ms）必须被放行，不能被 sendDrops 挤占窗口；" +
                "sendDrops 授予 $sendDropsGrants 次，carGranted=$carGranted",
            carGranted,
        )
        assertEquals(
            "拥塞期（q>0）不得授予 sendDrops 来源的 IDR（issue #534 候选 A）",
            0,
            sendDropsGrants,
        )
    }

    /**
     * 拥塞期连续丢帧 2s（q=8），2000ms 队列排空后合并补帧：只允许每个窗口 1 次。
     *
     * 基线（红）：q 被忽略，每 1000ms 窗口授予 2 次（0/50/1000/1050/…共 8 次）；
     * 补丁（绿）：q>0 期间 0 次，排空后只在 2000ms 与 3000ms 各 1 次。
     */
    @Test
    fun `sendDrops is coalesced to one grant per window after the queue drains`() {
        var gate = SyncRequestGate()
        val grants = mutableListOf<Long>()
        for (t in 0L..3500L step 50L) {
            val queued = if (t < 2000L) 8 else 0
            val next = sendDropsAcquire(gate, t, queued) ?: continue
            gate = next
            grants.add(t)
        }
        assertEquals(
            "sendDrops 必须等队列排空（q==0）且距上次授予满一个窗口才合并补一次（issue #534 候选 A）",
            listOf(2000L, 3000L),
            grants,
        )
    }

    /**
     * D：sendDrops 的授予与 car request 分开计数，不得占用共享窗口的 2 个名额。
     *
     * 基线（红）：1400ms 的 sendDrops 授予写进同一个窗口 → 1500ms 的第 2 个 car request 被吞；
     * 补丁（绿）：sendDrops 记在自己的计数器里，1450ms 与 1500ms 两次 car request 都放行。
     */
    @Test
    fun `sendDrops grant does not consume the car request window`() {
        var gate = SyncRequestGate()
        gate = gate.tryAcquire(0L)!!
        gate = gate.tryAcquire(300L)!!
        // 1400ms：距最近一次授予（300ms）已满 1000ms，且 q=0 → sendDrops 放行。
        val afterSendDrops = sendDropsAcquire(gate, 1400L, queued = 0)
        assertTrue(
            "q=0 且距上次任意授予满一个窗口时 sendDrops 必须放行；实际为空",
            afterSendDrops != null,
        )
        gate = afterSendDrops!!
        val car1 = gate.tryAcquire(1450L)
        assertTrue("sendDrops 授予后的第 1 个 car request（1450ms）必须放行", car1 != null)
        val car2 = car1!!.tryAcquire(1500L)
        assertTrue(
            "sendDrops 的授予不得占用 car request 的窗口名额：1450ms 的 car request 放行后，" +
                "1500ms 的第 2 个仍须放行（issue #534 候选 D）",
            car2 != null,
        )
    }

    /**
     * 源码钉子：sendDrops 不得再直接走与 car request 共用的 `requestSyncFrameThrottled`，
     * 必须改走 `SyncRequestGate` 的降权入口。
     */
    @Test
    fun `sendDrops must use the demoted gate entry instead of the shared throttle`() {
        val source = sourceOf("vd-server/src/main/java/com/dilinkauto/vdserver/GlPipeline.kt")
        assertFalse(
            "GlPipeline 不得再让 sendDrops 直接走 requestSyncFrameThrottled" +
                "（与 car request 共用 1000ms/2 窗口，issue #534）",
            source.contains("requestSyncFrameThrottled(encoder, \"sendDrops\")"),
        )
        assertTrue(
            "GlPipeline 的 sendDrops 必须走 SyncRequestGate 的降权入口（tryAcquireSendDrops）",
            source.contains("tryAcquireSendDrops("),
        )
    }

    /** Gradle 测试工作目录不保证是仓库根，向上找到含源文件的目录。 */
    private fun sourceOf(relativePath: String): String {
        var dir: java.io.File? = java.io.File(".").absoluteFile
        while (dir != null) {
            val candidate = java.io.File(dir, relativePath)
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
        }
        error("找不到 $relativePath —— 测试工作目录：${java.io.File(".").absolutePath}")
    }
}
