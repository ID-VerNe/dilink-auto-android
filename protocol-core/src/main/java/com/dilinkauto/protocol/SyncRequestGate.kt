package com.dilinkauto.protocol

/**
 * IDR 补帧请求闸门：**滑动窗口内限次**（issue #75 的单一来源，issue #163 改窗口语义）。
 *
 * 车机（app-server）与手机（vd-server）各有一道闸门，两端必须用同一个状态机，否则
 * 「车机放行、手机吞掉」的死区会回来（issue #75：两端 500ms / 1000ms 不一致，导致
 * 距上次授予 500–999ms 的请求白跑一趟，只能干等自然 GOP）。
 *
 * 旧实现是「距上次放行 ≥ [VideoConfig.SYNC_FRAME_REQUEST_WINDOW_MS]」的硬性间隔，
 * 等价于窗口内只放行 1 次：第 8 次重同步恢复 305ms 后再次断链时，第二次请求被直接吞掉，
 * 车机只能等 3s 的自然 IDR，跳过 87 个 P 帧、冻结 2894ms（issue #163 现场日志）。
 * 改成「[windowMs] 内最多放行 [maxPerWindow] 次」后，二次缺口能被及时补给，同时窗口内
 * 仍限次，不会放开 issue #70 / #55 担心的 IDR 风暴。
 *
 * 状态是不可变列表，调用方只需要持有最新实例（车机用 `AtomicReference` + CAS，
 * 手机在管线单线程内直接赋值），判定本身是纯函数，便于脱机单测。
 *
 * @property windowMs 滑动窗口长度（毫秒）。
 * @property maxPerWindow 窗口内允许放行的最大次数。
 * @property grantsMs 窗口内已放行的请求时刻（`elapsedRealtime` 毫秒）。按 `tryAcquire` 的调用
 *   时序依次追加，故天然按时间戳升序；长度 ≤ [maxPerWindow]。
 * @property sendDropsGrantsMs issue #534：`sendDrops` 来源已放行的时刻，与 [grantsMs] **分开
 *   计数**——丢帧是拥塞的产物，它的授予不写进共享窗口，也不占 `car request` / `bitrate drop`
 *   的窗口名额。
 */
data class SyncRequestGate(
    val windowMs: Long = VideoConfig.SYNC_FRAME_REQUEST_WINDOW_MS,
    val maxPerWindow: Int = VideoConfig.SYNC_FRAME_REQUEST_MAX_PER_WINDOW,
    val grantsMs: List<Long> = emptyList(),
    val sendDropsGrantsMs: List<Long> = emptyList(),
) {
    /**
     * 尝试在 [nowMs] 放行一次请求。纯函数：无论放行还是拒绝都不修改自身。
     *
     * @return 放行时返回**新状态**（调用方需用它替换旧状态）；窗口已满时返回 `null`。
     */
    fun tryAcquire(nowMs: Long): SyncRequestGate? {
        val inWindow = grantsMs.filter { nowMs - it < windowMs }
        if (inWindow.size >= maxPerWindow) return null
        return copy(grantsMs = inWindow + nowMs)
    }

    /**
     * issue #534：尝试放行一次 **`sendDrops` 来源**的 IDR 请求（丢帧驱动的补帧，候选 A + D）。
     *
     * 现场（issue #534，3h10m 长会话三次 6–13s 冻结）：旧实现每次 `stats.dropped > 0` 都与
     * `car request` 共用 [tryAcquire] 的 1000ms/2 窗口 —— 拥塞期 sendDrops 每拍刷满窗口
     * （session #9 限流 372 条里 sendDrops 367、car request 3），车机显式请求反被吞；偶发
     * 放行的 sendDrops IDR 又在 q=8 的满队列里生成 26–94KB 关键帧、驱逐 P 帧 → 继续丢帧。
     *
     * 规则：
     *  - 拥塞期不发：[queued]（发送队列深度）`> 0` 直接拒绝；队列排空后才补；
     *  - 合并：距最近一次**任意来源**授予（[latestGrantMs]）不足一个窗口拒绝，
     *    即至多 1 个窗口 1 次 sendDrops 授予；
     *  - 分开计数（D）：授予只追加到 [sendDropsGrantsMs]，不写 [grantsMs]，不占
     *    `car request` / `bitrate drop` 的窗口名额；[tryAcquire] 的既有语义不变。
     *
     * @return 放行时返回新状态；拥塞或冷却未满时返回 `null`。
     */
    fun tryAcquireSendDrops(nowMs: Long, queued: Int): SyncRequestGate? {
        val lastGrant = latestGrantMs()
        val allowed = queued <= 0 && (lastGrant == null || nowMs - lastGrant >= windowMs)
        if (!allowed) return null
        val kept = sendDropsGrantsMs.filter { nowMs - it < windowMs }
        return copy(sendDropsGrantsMs = kept + nowMs)
    }

    /** 最近一次**任意来源**（共享窗口或 sendDrops）的授予时刻；从未授予返回 `null`。 */
    fun latestGrantMs(): Long? = (grantsMs + sendDropsGrantsMs).maxOrNull()
}
