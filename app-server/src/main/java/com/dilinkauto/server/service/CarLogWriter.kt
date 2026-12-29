package com.dilinkauto.server.service

import android.util.Log
import com.dilinkauto.protocol.AsyncLogQueue
import com.dilinkauto.protocol.Channel
import com.dilinkauto.protocol.Connection
import com.dilinkauto.protocol.DataMsg
import com.dilinkauto.protocol.FrameCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/**
 * Car → phone log relay.
 *
 * Callers do a non-blocking [send] (logcat + queue); a dedicated coroutine on
 * [Dispatchers.IO] formats, encodes, and ships each line as a [DataMsg.CAR_LOG]
 * frame on the control connection. When the control connection is down, lines
 * are buffered in a bounded [logBuffer] (10k cap) and flushed on reconnect, so
 * diagnostic context around disconnects/crashes is preserved.
 *
 * Extracted from [CarConnectionService] to isolate the log machinery from the
 * connection state machine.
 */
internal class CarLogWriter(
    private val tag: String,
    /** 单调时钟（毫秒），供积压延迟统计使用；单测可注入假时钟。 */
    private val nowMs: () -> Long = { android.os.SystemClock.elapsedRealtime() },
    private val controlConnectionProvider: () -> Connection?,
) {
    private data class LogEntry(val msg: String, val level: String, val enqueuedMs: Long)

    /**
     * issue #266：离线缓冲条目必须带产生时刻的单调时钟。
     *
     * 旧实现只存已格式化的 `String`，入队时刻丢失，flush 时无法回答「这行压了多久」，
     * 现场 `grep 'CarLog backlog'` 对断线积压永远 0 行。`line` 里已含出队时刻的墙钟
     * 时间戳，flush 时**不重新格式化**，否则时间戳会被改写成重连时刻。
     */
    private data class BufferedLine(val line: String, val enqueuedMs: Long)

    /** Off-thread log queue: callers do a non-blocking offer; bounded at 1024. */
    private val logQueue = AsyncLogQueue<LogEntry>(1024)
    private val writerJob = Job()
    private val scope = CoroutineScope(writerJob + Dispatchers.IO)

    // Buffer used when the control connection is down. ConcurrentLinkedQueue for
    // multi-thread puts (touch-sender, video decoder, USB receiver all log).
    private val buffer = ConcurrentLinkedQueue<BufferedLine>()

    // O(1) counter for the cap check — ConcurrentLinkedQueue.size() is O(n) and
    // was called per log line on the disconnected path.
    private val bufferCount = AtomicInteger(0)

    private val tsFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")

    /** issue #206：回传积压的限流上报（每 5s 最多一行）。 */
    private val backlogReporter = CarLogBacklogReporter(nowMs)

    /** issue #537：离线积压滞留超过 5s 时只保留最新 N 条并打 `droppedBacklog=K`。 */
    private val replayTruncator = CarLogReplayTruncator()

    private companion object {
        /** 离线缓冲上限（行）：车机内存有限，断线期间只留最近的上下文。 */
        const val MAX_BUFFER_LINES = 10000

        /**
         * 写队列高水位阈值：保留至少一半写队列余量给控制帧（HANDSHAKE_REQUEST /
         * DISCONNECT）与 HEARTBEAT_ACK，避免离线日志回放把 64 槽写队列打满。
         */
        const val FLUSH_QUEUE_HIGH_WATER = Connection.QUEUE_CAPACITY / 2

        /** 写队列达到高水位时的让出等待间隔（毫秒）。 */
        const val FLUSH_PACE_DELAY_MS = 2L

        /** 离线回放每发送一个小批次主动让出一次调度，减少弱核 CPU 饥饿。 */
        const val FLUSH_CHUNK_SIZE = 16
    }

    @Volatile private var enabled: Boolean = false

    @Volatile private var started: Boolean = false

    /** 当前是否开启诊断日志（供 AltitudeProvider 等按需采样门控读取）。 */
    val isEnabled: Boolean get() = enabled

    /** Release builds default to off; the phone toggles via LOG_TOGGLE. */
    fun setEnabled(value: Boolean) {
        enabled = value
    }

    /**
     * Start of a new session: drop anything buffered from the previous one.
     *
     * The offline buffer is only meaningful for the session that produced it —
     * carrying 10k lines of a previous session's disconnect context into the
     * next one wastes memory on a 4GB device and flushes stale context on
     * reconnect (audit S-L4). Called by [CarConnectionService.startConnection].
     *
     * [keepMarkers] 命中的行跨会话保留：这些行恰好产生在断线瞬间 —— 此时控制链路已断，
     * 只能进 buffer，而下个会话的 [beginSession] 会把它清掉，于是最需要看见的结论永远
     * 到不了手机。
     *  - `BydVehicleProbe.TAG`：探针的 `skipped` / `crashed`（issue #188）；
     *  - `[Connect]`：用户断开后哪些自动入口被挡下来、下一次连接由谁发起（issue #201）。
     *
     * Deliberately does NOT clear [logQueue]: lines still queued there belong
     * to the teardown that just finished and are worth shipping.
     */
    fun beginSession(vararg keepMarkers: String) {
        val kept = ArrayList<BufferedLine>()
        while (true) {
            val buffered = buffer.poll() ?: break
            bufferCount.decrementAndGet()
            if (keepMarkers.any { buffered.line.contains(it) }) kept.add(buffered)
        }
        for (buffered in kept) {
            // 重放路径同样受 [MAX_BUFFER_LINES] 约束，避免多次「连不上→重连」把保留行堆上去。
            if (bufferCount.get() >= MAX_BUFFER_LINES) break
            buffer.add(buffered)
            bufferCount.incrementAndGet()
        }
    }

    /** Idempotent — safe to call from [CarConnectionService.onCreate]. */
    fun start() {
        if (started) return
        started = true
        scope.launch {
            try {
                logQueue.consume { entry ->
                    try {
                        // issue #206：先量「产生 → 写出」的延迟，再真正写出。
                        reportBacklogIfAny(entry.enqueuedMs)
                        val ts = LocalTime.now().format(tsFormatter)
                        // issue #276：行尾带上产生时刻的车机单调时钟，手机用它 +
                        // 握手基准换算「产生 → 落盘」延迟；行首 [ts][level] 格式不变。
                        // 离线 buffered 行存的也是这条已格式化串，mono 仍是产生时刻。
                        val line = com.dilinkauto.protocol.LogLine.bracketed(
                            ts,
                            entry.level,
                            com.dilinkauto.protocol.CarLogMonoTag.append(entry.msg, entry.enqueuedMs),
                        )
                        val conn = controlConnectionProvider()
                        if (conn != null && conn.isConnected) {
                            // 先按节拍回放离线缓冲，再发当前在线行，保持严格 FIFO。
                            flushBuffer(conn)
                            if (conn.isConnected) {
                                try {
                                    waitForWriteQueueHeadroom(conn)
                                    if (conn.isConnected) {
                                        sendCarLog(conn, line)
                                    } else {
                                        bufferLine(line, entry.enqueuedMs)
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    bufferLine(line, entry.enqueuedMs)
                                }
                            } else {
                                bufferLine(line, entry.enqueuedMs)
                            }
                        } else {
                            // 断线期间写入有界缓冲，上限 [MAX_BUFFER_LINES]。
                            bufferLine(line, entry.enqueuedMs)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        // Never let the writer die on a single bad entry.
                    }
                }
            } catch (_: CancellationException) {
                // shutdown
            }
        }
    }

    /** Log to logcat (honoring [enabled]) and enqueue for phone relay. */
    fun send(msg: String, level: String = "I") {
        if (!enabled) return
        write(msg, level)
    }

    /**
     * 绕过 [enabled] 的强制上报（issue #188 探针这类一次性诊断用）。
     *
     * 不能靠临时 `setEnabled(true)` 实现：那会和手机下发的 `LOG_TOGGLE` 抢同一个开关，
     * 结束时还原还会把用户刚打开的日志关掉（#72 回归）。
     */
    fun sendUnconditional(msg: String, level: String = "I") = write(msg, level)

    private fun write(msg: String, level: String) {
        when (level) {
            "D" -> Log.d(tag, msg)
            "W" -> Log.w(tag, msg)
            "E" -> Log.e(tag, msg)
            else -> Log.i(tag, msg)
        }
        logQueue.offer(LogEntry(msg, level, nowMs()))
    }

    private fun bufferLine(line: String, enqueuedMs: Long) {
        if (bufferCount.get() < MAX_BUFFER_LINES) {
            buffer.add(BufferedLine(line, enqueuedMs))
            bufferCount.incrementAndGet()
        }
    }

    /**
     * 通过单协程挂起发送 CAR_LOG 帧，避免每行额外派发独立协程。
     */
    private suspend fun sendCarLog(conn: Connection, text: String) {
        conn.sendFrameSuspending(
            FrameCodec.Frame(Channel.DATA, DataMsg.CAR_LOG, text.toByteArray(Charsets.UTF_8)),
        )
    }

    /**
     * 等待控制连接写队列留出余量，确保控制帧与心跳应答不会被日志突发堵死。
     */
    private suspend fun waitForWriteQueueHeadroom(conn: Connection) {
        while (conn.isConnected && conn.pendingSends >= FLUSH_QUEUE_HIGH_WATER) {
            delay(FLUSH_PACE_DELAY_MS)
        }
    }

    /**
     * 回传积压的可见化（issue #206）。
     *
     * 延迟用**车机本机的单调时钟**度量（入队时刻 → 出队时刻），不用墙上时钟：
     * 手机与车机存在约 0.8s 的时钟偏差（实车 `client.log:108` 外层 `16:35:05.418`
     * 比内嵌 `16:35:06.133` 早 0.7s），跨端直接相减会把偏差算成延迟。
     *
     * 告警行**绕开 [logQueue] 直发控制链路**：它本身就是「队列里有积压」的证据，
     * 再走队列会把自己排到积压后面，等它送达时早已不是当时的现场。
     * 不因此丢弃任何行 —— teardown / cleanup 关键行照旧全量写出。
     */
    private suspend fun reportBacklogIfAny(enqueuedMs: Long) {
        val conn = controlConnectionProvider() ?: return
        if (!conn.isConnected) return
        emitBacklog(conn, nowMs() - enqueuedMs)
    }

    /**
     * issue #266：重连后逐行 flush 离线缓冲，并把「离线滞留」也计入积压统计。
     *
     * 每行用**产生时刻**的单调时钟算延迟（含在线排队 + 离线滞留），命中阈值时
     * 先发告警行、再发该行本体；告警行自己受 5s 限流，不会把 1 万行 flush 刷爆。
     * 在单协程内按写队列高水位与小批次让出节拍回放，避免挤占控制帧队列槽位。
     */
    private suspend fun flushBuffer(conn: Connection) {
        // issue #537：先把滞留超过 5s 的旧积压截断（只回放最新 N 条 + droppedBacklog 标记）。
        dropStaleBacklog(conn)
        var sentInChunk = 0
        while (conn.isConnected) {
            waitForWriteQueueHeadroom(conn)
            if (!conn.isConnected) break
            val buffered = buffer.poll() ?: break
            bufferCount.decrementAndGet()
            emitBacklog(conn, nowMs() - buffered.enqueuedMs)
            try {
                sendCarLog(conn, buffered.line)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                break
            }
            if (++sentInChunk >= FLUSH_CHUNK_SIZE) {
                sentInChunk = 0
                yield()
            }
        }
    }

    /**
     * issue #537：离线积压超过截断阈值时的回放截断。
     *
     * 队首（最旧）一行滞留严格超过阈值时，按 [CarLogReplayTruncator] 只保留最新 N 条：
     * 先经 [sendCarLog] 直发一行 `CarLog backlog truncated: droppedBacklog=K delay=Xms`
     * 标记（同 [emitBacklog] 绕过队列），发送成功后才从 FIFO 队首丢弃最旧的 K 行；
     * 标记发不出去时不丢行，留给下一次重连重新判定，避免日志静默变少。
     *
     * @return 本轮实际丢弃的旧行数。
     */
    private suspend fun dropStaleBacklog(conn: Connection): Int {
        val bufferedCount = bufferCount.get()
        val oldest = if (bufferedCount > 0) buffer.peek() else null
        val oldestDelayMs = oldest?.let { (nowMs() - it.enqueuedMs).coerceAtLeast(0L) } ?: 0L
        val dropCount = oldest?.let { replayTruncator.dropCount(oldestDelayMs, bufferedCount) } ?: 0
        if (dropCount <= 0) return 0

        val markerSent = try {
            val marker = carLogDroppedBacklogLine(dropCount, oldestDelayMs)
            Log.w(tag, marker)
            val ts = LocalTime.now().format(tsFormatter)
            sendCarLog(conn, com.dilinkauto.protocol.LogLine.bracketed(ts, "W", marker))
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 标记没发出去就不丢弃，留给下一次重连重新判定，避免日志静默变少。
            false
        }

        var dropped = 0
        if (markerSent) {
            while (dropped < dropCount && buffer.poll() != null) {
                bufferCount.decrementAndGet()
                dropped++
            }
        }
        return dropped
    }

    private suspend fun emitBacklog(conn: Connection, delayMs: Long) {
        val line = backlogReporter.onDrained(
            delayMs = delayMs,
            backlog = logQueue.pendingCount + bufferCount.get(),
        ) ?: return
        Log.w(tag, line)
        try {
            val ts = LocalTime.now().format(tsFormatter)
            sendCarLog(
                conn,
                com.dilinkauto.protocol.LogLine.bracketed(ts, "W", line),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 诊断行发不出去不影响正常日志路径
        }
    }

    /**
     * Cancel the writer coroutine and close the queue. Called from
     * [CarConnectionService.shutdown].
     *
     * The queue must be closed, not just the job cancelled: a consumer parked
     * in `take()` on cancel never drains, and an unclosed queue keeps every
     * entry it holds alive for the rest of the process (audit S-L4).
     */
    fun shutdown() {
        writerJob.cancel()
        logQueue.close()
        // Drop anything still buffered — the writer is gone, so flushing is
        // impossible and the entries would otherwise pin memory forever.
        while (true) {
            if (buffer.poll() == null) break
        }
        bufferCount.set(0)
    }
}
