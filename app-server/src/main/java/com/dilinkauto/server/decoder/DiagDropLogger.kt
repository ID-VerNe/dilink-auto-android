package com.dilinkauto.server.decoder

/**
 * 微重同步丢弃日志的限流出口（issue #535）。
 *
 * 把「事件计数 + 时间窗口限流 + 行格式（`src=` / `suppressed=`）」收在一处，[VideoDecoder]
 * 的四个丢弃点只调用对应方法：既不把日志细节散进状态机，也不继续撑大 VideoDecoder
 * （detekt `LargeClass` 阈值 600 行）。
 *
 * 线程模型同 [LogRateLimiter]：网络线程与喂帧线程都会调用，内部加锁。
 */
internal class DiagDropLogger(
    clock: () -> Long,
    private val emitW: (String) -> Unit,
) {
    private val limiter = LogRateLimiter(clock = clock)

    fun reset() = limiter.reset()

    fun feedSkip(skipCount: Long) {
        val gate = limiter.onEvent(DIAG_SRC_FEED_SKIP)
        if (!gate.shouldLog) return
        emitW(
            "Resync: skipping P-frame #$skipCount until next IDR " +
                "(src=$DIAG_SRC_FEED_SKIP, suppressed=${gate.suppressed})",
        )
    }

    fun resyncRecv(resyncSkippedFrames: Long, receivedNow: Long, queueSize: Int) {
        val gate = limiter.onEvent(DIAG_SRC_RESYNC_RECV)
        if (!gate.shouldLog) return
        emitW(
            "Resync: dropped P-frame at receive #$resyncSkippedFrames until next IDR " +
                "(receive=$receivedNow, queue=$queueSize, " +
                "src=$DIAG_SRC_RESYNC_RECV, suppressed=${gate.suppressed})",
        )
    }

    fun queueEvict(dropped: Long, keysDropped: Long) {
        val gate = limiter.onEvent(DIAG_SRC_QUEUE_EVICT)
        if (!gate.shouldLog) return
        emitW(
            "Queue full — evicted for KEYFRAME #$dropped " +
                "(keys_dropped=$keysDropped, src=$DIAG_SRC_QUEUE_EVICT, " +
                "suppressed=${gate.suppressed})",
        )
    }

    fun queueFullP(dropped: Long, receivedNow: Long) {
        val gate = limiter.onEvent(DIAG_SRC_QUEUE_FULL_P)
        if (!gate.shouldLog) return
        emitW(
            "Queue full — dropped incoming P-frame #$dropped " +
                "(receive=$receivedNow, src=$DIAG_SRC_QUEUE_FULL_P, suppressed=${gate.suppressed})",
        )
    }
}
