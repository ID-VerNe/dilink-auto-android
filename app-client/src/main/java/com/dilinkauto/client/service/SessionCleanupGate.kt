package com.dilinkauto.client.service

/**
 * issue #538-b：会话收尾闸门的判定结果。
 */
internal enum class CleanupDecision {
    /** 本代际取得唯一一次收尾权（活跃代际同步清零）。 */
    RUN,

    /** `sessionId <= 0`：没有归属任何会话（WAITING/IDLE 或监听循环尚未 accept），静默空操作。 */
    NO_SESSION,

    /** 该代际已经收尾过，幂等跳过。 */
    ALREADY_CLEANED,

    /** 该代际已被更新的会话取代（或不是当前活跃代际），跳过。 */
    STALE,
}

/**
 * issue #538-b：`ConnectionService.cleanupSession` 的代际幂等闸门（纯逻辑，无 Android 依赖）。
 *
 * 现场（`client.log:36341-36345`、`:257`）出现两类收尾噪声：
 *  - `cleanupSession: stale session #0 (active #10) — skipping`：监听循环在 `Connection.accept`
 *    返回前被取消（切网重启监听 / `stopEverything`），局部 `sessionId` 仍是 0 哨兵，被拿去和
 *    上一代残留的 `activeSessionId` 做代际比较；
 *  - 同一条 `cleanupSession: tearing down session #10` 连打两次（第二次走 `empty session`）：
 *    `stopEverything()` / `handleHandshake()` 把收尾护栏对同一代际重新上膛。
 *
 * 闸门把「当前活跃代际」与「已收尾代际」放进同一把锁里：
 *  - 每个代际最多一次 [CleanupDecision.RUN]，收尾时同步把活跃代际清零（WAITING 即「无会话」）；
 *  - `0` 哨兵永远判为 [CleanupDecision.NO_SESSION]，不进入收尾、不消耗护栏。
 *
 * 防 #538 复发（墓碑）：[SessionCleanupGateTest] 钉状态机，[ConnectionServiceCleanupWiringTest]
 * 钉 `ConnectionService` 的接线。
 */
internal class SessionCleanupGate {

    /** 当前活跃会话代际；0 = 没有活跃会话（WAITING / IDLE）。 */
    @Volatile
    var activeSessionId: Int = 0
        private set

    /** 最近一次取得收尾权的会话代际；0 = 尚无收尾记录。 */
    @Volatile
    var lastCleanedSessionId: Int = 0
        private set

    /** 新会话 accept 后登记代际并开闸；0 / 负数（非法代际）忽略。 */
    @Synchronized
    fun onSessionAccepted(sessionId: Int) {
        if (sessionId <= 0) return
        activeSessionId = sessionId
    }

    /**
     * 为 [sessionId] 申请收尾执行权。
     *
     * 判定顺序：`sessionId <= 0` → [CleanupDecision.NO_SESSION]；同一代际已收尾 →
     * [CleanupDecision.ALREADY_CLEANED]；不是当前活跃代际 → [CleanupDecision.STALE]；
     * 否则占用本代际唯一一次收尾权并清零活跃代际 → [CleanupDecision.RUN]。
     */
    @Synchronized
    fun tryBeginCleanup(sessionId: Int): CleanupDecision = when {
        sessionId <= 0 -> CleanupDecision.NO_SESSION
        sessionId == lastCleanedSessionId -> CleanupDecision.ALREADY_CLEANED
        sessionId != activeSessionId -> CleanupDecision.STALE
        else -> {
            lastCleanedSessionId = sessionId
            activeSessionId = 0
            CleanupDecision.RUN
        }
    }

    /** 该代际是否仍是当前活跃会话（握手失败等迟到路径的守卫）。 */
    @Synchronized
    fun isActive(sessionId: Int): Boolean = sessionId > 0 && sessionId == activeSessionId

    /** 该代际是否已经收尾过（把迟到失败静默归类为「已清理」，不刷 stale 日志）。 */
    @Synchronized
    fun wasCleaned(sessionId: Int): Boolean = sessionId > 0 && sessionId == lastCleanedSessionId
}
