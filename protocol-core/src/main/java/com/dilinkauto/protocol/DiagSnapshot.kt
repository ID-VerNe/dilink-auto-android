package com.dilinkauto.protocol

/**
 * 卡顿 / 控制断流现场自动快照的纯逻辑（issue #533）。
 *
 * 实车外出没有电脑 / 抓包环境，`dumpsys wifi`、`adb logcat`、`/proc/net/tcp` 都拿不到；
 * 现场 `client.log:5043-5046` 那次 14s 控制断流无法区分「AP/Wi-Fi 侧」还是「手机接收线程
 * 被挂起」。本文件只放不依赖 Android API 的规则，Android 采集端（app-client / app-server）
 * 与协议层共用同一套判据与格式：
 *
 *  - [DiagTriggerGate]：五类触发（`STALL ≥ 2000ms` / `STALLED` / 控制帧 `0x4` 间隙 > 6s /
 *    `CarLog rx > 2000ms` / 抖动缓冲连续丢帧 ≥ 3）共用 30s 去抖窗口，时间由调用方注入；
 *  - [DiagSnapshot.format]：单行 `[DiagSnapshot] k=v ...`，值清洗为可打印 ASCII，
 *    硬保证 UTF-8 字节数 ≤ 4096（超预算丢尾部字段并追加 ` truncated=N`）；
 *  - [DiagSnapshot.ringPrune]：`filesDir/diag/` 下的 `*.txt` 环形裁剪，只保留最新 20 条。
 *
 * 采集 / 落盘任何异常由调用方就地吞掉并计数，本文件不抛异常、不碰 I/O。
 */
object DiagSnapshot {

    /** 现场 `grep` 的固定行首标记。 */
    const val MARKER = "[DiagSnapshot]"

    /** 单条快照的硬上限（UTF-8 字节）。 */
    const val MAX_BYTES = 4096

    /** 单个字段值的字符上限（超长截断为 `...`）。 */
    const val MAX_VALUE_CHARS = 200

    /** 文件环形保留的最近条数。 */
    const val RING_KEEP = 20

    /** 去抖窗口：30s 内只采一次。 */
    const val DEBOUNCE_MS = 30_000L

    /** `STALL` 触发阈值（`STALLED` 无阈值，命中即触发）。 */
    const val STALL_MS = 2_000L

    /** 控制帧 `0x4`（HEARTBEAT_ACK）相邻间隙触发阈值：心跳 3s → 漏 ≥ 2 拍。 */
    const val CONTROL_GAP_MS = 6_000L

    /** `CarLog rx`（车机产生 → 手机落盘）触发阈值。 */
    const val CAR_LOG_RX_MS = 2_000L

    /** 抖动缓冲「连续丢最旧帧」触发所需帧数。 */
    const val JITTER_DROP_STREAK = 3

    /** 触发原因：`STALL` 且间隔 ≥ 2s。 */
    const val REASON_STALL = "stall"

    /** 触发原因：`STALLED`（3s 确认停摆）。 */
    const val REASON_STALLED = "stalled"

    /** 触发原因：控制帧 `0x4` 间隙 > 6s。 */
    const val REASON_CTRL_GAP = "ctrl_gap"

    /** 触发原因：`CarLog rx > 2000ms`。 */
    const val REASON_CARLOG_RX = "carlog_rx"

    /** 触发原因：音频抖动缓冲连续丢帧 ≥ 3。 */
    const val REASON_JITTER_FULL = "jitter_full"

    private const val TRUNCATED_PREFIX = " truncated="
    private const val KEY_MAX_CHARS = 32
    private const val MIN_VALUE_CHARS = 4
    private const val ELLIPSIS = "..."
    private const val PRINTABLE_MIN = '!'
    private const val PRINTABLE_MAX = '~'
    private const val KEY_CHARS = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_"

    /**
     * 把字段值清洗成可打印 ASCII：空白 / 控制符 / 非 ASCII / `=` 一律替换为 `_`。
     *
     * 结果不含空格与换行，日志行永远是单行、可按 `k=v` 空格分隔解析；`=` 被替换是
     * 避免值里出现第二个 `=` 破坏解析。
     */
    fun sanitizeValue(raw: String, maxChars: Int = MAX_VALUE_CHARS): String {
        val limit = maxChars.coerceAtLeast(MIN_VALUE_CHARS)
        val sb = StringBuilder()
        for (ch in raw) {
            if (sb.length >= limit) {
                return sb.substring(0, limit - ELLIPSIS.length) + ELLIPSIS
            }
            sb.append(if (ch in PRINTABLE_MIN..PRINTABLE_MAX && ch != '=') ch else '_')
        }
        return sb.toString()
    }

    /** 字段名同样清洗，且限制长度（字段名由本仓库常量给出，这里是防御性兜底）。 */
    fun sanitizeKey(raw: String): String {
        val sb = StringBuilder()
        for (ch in raw.take(KEY_MAX_CHARS)) {
            sb.append(if (ch in KEY_CHARS) ch else '_')
        }
        return if (sb.isEmpty()) "k" else sb.toString()
    }

    /**
     * 拼出单行快照：`[DiagSnapshot] k=v k=v ...`。
     *
     * 输出全为 ASCII（标记、字段名、清洗后的值、截断后缀），字符数即 UTF-8 字节数。
     * 预算按顺序装字段：装不下的字段被丢弃并计入 ` truncated=N`（后缀空间在装填前预留），
     * 因此最终长度必然 ≤ [maxBytes]；预算小到连标记都放不下时截断标记本身。
     */
    fun format(fields: List<Pair<String, String>>, maxBytes: Int = MAX_BYTES): String {
        val budget = maxBytes.coerceAtLeast(1)
        if (MARKER.length > budget) return MARKER.substring(0, budget)
        val sb = StringBuilder(MARKER)
        var used = MARKER.length
        val reserve = TRUNCATED_PREFIX.length + fields.size.toString().length
        var dropped = 0
        for ((key, value) in fields) {
            val token = " " + sanitizeKey(key) + "=" + sanitizeValue(value)
            if (used + token.length + reserve > budget) {
                dropped++
            } else {
                sb.append(token)
                used += token.length
            }
        }
        if (dropped > 0) {
            val suffix = TRUNCATED_PREFIX + dropped
            if (used + suffix.length <= budget) sb.append(suffix)
        }
        return sb.toString()
    }

    /**
     * 文件环形裁剪：给定目录下 `*.txt` 文件名，返回应删除的最旧名字（保留最新 [keep] 条）。
     *
     * 文件名是 `yyyyMMdd-HHmmss-SSS.txt`，字典序即时间序；不依赖文件 mtime（复制/恢复后
     * mtime 不可信）。
     */
    fun ringPrune(names: List<String>, keep: Int = RING_KEEP): List<String> {
        val sorted = names.sorted()
        val excess = sorted.size - keep.coerceAtLeast(1)
        return if (excess <= 0) emptyList() else sorted.subList(0, excess).toList()
    }
}

/** 一次命中的触发：固定原因（`DiagSnapshot.REASON_*`）+ 触发明细字段（如 `gapMs=2010`）。 */
data class DiagTrigger(val reason: String, val fields: List<Pair<String, String>>)

/**
 * 触发判据 + 30s 去抖（issue #533）。
 *
 * 时间由调用方注入（`nowMs`，两端都用 `SystemClock.elapsedRealtime()`），单测可注入任意
 * 时间线；所有入口 `@Synchronized`（车机侧视频喂帧线程与音频网络线程会同时进来）。
 * 返回非 null 表示「本次应当采集一条快照」，窗口内被吞掉的触发计入 [suppressed]。
 */
class DiagTriggerGate(
    private val debounceMs: Long = DiagSnapshot.DEBOUNCE_MS,
    private val stallMs: Long = DiagSnapshot.STALL_MS,
    private val controlGapMs: Long = DiagSnapshot.CONTROL_GAP_MS,
    private val carLogRxMs: Long = DiagSnapshot.CAR_LOG_RX_MS,
    private val jitterStreak: Int = DiagSnapshot.JITTER_DROP_STREAK,
) {

    private var lastCaptureMs: Long? = null
    private var lastAckMs: Long? = null
    private var dropStreak = 0
    private var suppressedCount = 0

    /** 被 30s 去抖吞掉的触发次数（只增不减，诊断 / 单测用）。 */
    val suppressed: Int
        get() = synchronized(this) { suppressedCount }

    /** `STALL gapMs`：只有 ≥ [stallMs]（默认 2000ms）才触发。 */
    @Synchronized
    fun onStall(gapMs: Long, nowMs: Long): DiagTrigger? =
        if (gapMs >= stallMs) {
            gate(DiagTrigger(DiagSnapshot.REASON_STALL, listOf("gapMs" to gapMs.toString())), nowMs)
        } else {
            null
        }

    /** `STALLED`：命中即触发（分级策略已保证 gap ≥ 3s）。 */
    @Synchronized
    fun onStalled(gapMs: Long, nowMs: Long): DiagTrigger? =
        gate(DiagTrigger(DiagSnapshot.REASON_STALLED, listOf("gapMs" to gapMs.toString())), nowMs)

    /**
     * 控制帧入口：只认 `HEARTBEAT_ACK(0x04)`，相邻两帧间隙严格大于 [controlGapMs] 才触发。
     *
     * 首个 `0x4` 只建基线；`HANDSHAKE_REQUEST` / `DISCONNECT` 复位基线 —— 否则上一个会话
     * 结束到新会话开始之间的空档会被当成一次停顿。触发后基线前移到当前帧，同一轮恢复
     * 里紧随其后的 `0x4`（现场同毫秒 4 条）不会重复触发。
     */
    @Synchronized
    fun onControlFrame(type: Byte, nowMs: Long): DiagTrigger? {
        var trigger: DiagTrigger? = null
        when (type) {
            ControlMsg.HANDSHAKE_REQUEST, ControlMsg.DISCONNECT -> lastAckMs = null
            ControlMsg.HEARTBEAT_ACK -> {
                val prev = lastAckMs
                lastAckMs = nowMs
                val gap = if (prev == null) 0L else nowMs - prev
                if (prev != null && gap > controlGapMs) {
                    trigger = gate(
                        DiagTrigger(DiagSnapshot.REASON_CTRL_GAP, listOf("ctrlGapMs" to gap.toString())),
                        nowMs,
                    )
                }
            }
        }
        return trigger
    }

    /** `CarLog rx`（毫秒，保留符号）：`null` = 未知（老车机 / 无基准），负值不触发。 */
    @Synchronized
    fun onCarLogRx(delayMs: Long?, nowMs: Long): DiagTrigger? =
        if (delayMs != null && delayMs > carLogRxMs) {
            gate(DiagTrigger(DiagSnapshot.REASON_CARLOG_RX, listOf("rxMs" to delayMs.toString())), nowMs)
        } else {
            null
        }

    /**
     * 音频抖动缓冲每帧入队结果（`dropped` = 本帧挤掉的最旧帧数，0 = 正常入队）。
     *
     * 「连续 ≥ 3」按帧计：`dropped > 0` 累加、`== 0` 清零；达到 [jitterStreak] 触发并清零
     * （同一段连续丢帧只报一次，后续是否再报由 30s 去抖决定）。
     */
    @Synchronized
    fun onJitterEnqueue(dropped: Int, nowMs: Long): DiagTrigger? {
        var trigger: DiagTrigger? = null
        if (dropped > 0) {
            dropStreak++
            if (dropStreak >= jitterStreak) {
                trigger = gate(
                    DiagTrigger(DiagSnapshot.REASON_JITTER_FULL, listOf("jitterStreak" to dropStreak.toString())),
                    nowMs,
                )
                dropStreak = 0
            }
        } else {
            dropStreak = 0
        }
        return trigger
    }

    private fun gate(trigger: DiagTrigger, nowMs: Long): DiagTrigger? {
        val last = lastCaptureMs
        return if (last != null && nowMs - last < debounceMs) {
            suppressedCount++
            null
        } else {
            lastCaptureMs = nowMs
            trigger
        }
    }
}
