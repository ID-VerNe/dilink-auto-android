package com.dilinkauto.protocol

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * CAR_LOG 行尾的车机单调时刻标记（issue #276）。
 *
 * 车机回传日志时在行尾追加 `[mono=<产生时刻单调毫秒>]`；手机侧靠它 +
 * 握手建立的会话基准换算「产生 → 落盘」延迟。行首 `[ts][level] message`
 * 格式保持不变，现场既有的 grep 正则不受影响。
 */
object CarLogMonoTag {

    /** 行尾标记：`[mono=123456]`，手机换算后可能再跟 ` rx=12ms` / ` rx=-12ms`。 */
    private val TAIL = Regex("""\[mono=(\d+)](?: rx=-?\d+ms)?\s*$""")

    fun format(monoMs: Long): String = "[mono=$monoMs]"

    /** 在消息尾部追加标记；空消息也能安全拼接。 */
    fun append(msg: String, monoMs: Long): String =
        if (msg.isEmpty()) format(monoMs) else msg + " " + format(monoMs)

    /** 解析行尾标记；老车机没有该字段或格式不符时返回 null。 */
    fun parse(line: String): Long? =
        TAIL.find(line)?.groupValues?.get(1)?.toLongOrNull()
}

/**
 * 跨端 CarLog 时钟基准（issue #276）。
 *
 * 两端 `elapsedRealtime()` 各自从开机起算，直接把车机单调时刻与手机单调时刻
 * 相减毫无意义；两端墙钟又存在约 0.7-1s 的恒定差（2026-11-28 实测中位 -700ms），
 * 把「接收时刻 − 内嵌时刻」当延迟会读出负值。本类把「握手这一刻」当会话基准：
 *
 * ```
 * monoOffsetMs = phoneMonoAtBaseline - carMonoAtBaseline
 * 延迟 = phoneMonoNow - carMono - monoOffsetMs（保留符号，便于区分真 0 与采样误差）
 * ```
 *
 * 类不可变，跨会话由调用方重建（旧基准一行都不能带进新会话）。
 *
 * 墙钟只用于把行首时间戳换算成手机侧可读的「产生时刻」：
 * `phoneWallAtBaseline + (carMono - carMonoAtBaseline)`。握手单程（几毫秒）
 * 会落进这个换算里，但在 200ms 的判读量级下可忽略。
 *
 * @param carMonoAtBaselineMs 车机握手时刻的单调毫秒（`elapsedRealtime`）
 * @param carWallAtBaselineMs 车机握手时刻的墙钟毫秒（`currentTimeMillis`）
 * @param phoneMonoAtBaselineMs 手机收到同一握手时的单调毫秒
 * @param phoneWallAtBaselineMs 手机收到同一握手时的墙钟毫秒
 * @param wallClockFormatter 墙钟格式化器（单测注入确定性实现）
 */
class CarLogClockBridge(
    val carMonoAtBaselineMs: Long,
    val carWallAtBaselineMs: Long,
    val phoneMonoAtBaselineMs: Long,
    val phoneWallAtBaselineMs: Long,
    private val wallClockFormatter: (Long) -> String = { formatWallClock(it) },
) {

    /** 车机单调时钟 → 手机单调时钟的固定偏移。 */
    val monoOffsetMs: Long get() = phoneMonoAtBaselineMs - carMonoAtBaselineMs

    /**
     * 握手时刻的墙钟差（只用于诊断，不用于算延迟）。
     *
     * 车机没给墙钟（无 RTC 的 ROM，字段为 0）时为 `null`（issue #294）。
     */
    val wallSkewMs: Long?
        get() = if (carWallAtBaselineMs > 0) phoneWallAtBaselineMs - carWallAtBaselineMs else null

    /**
     * 「车机产生 → 手机落盘」延迟（毫秒，**保留符号**）。
     *
     * 负值来自握手采样单程误差（恰好压在基准前几毫秒产生的行）或长会话晶振漂移。
     * 保留符号而不是钳到 0，现场才能把 `rx=-3ms`（采样抖动）与 `rx=0ms`（真 0）
     * 区分开（issue #294）。判读口径：|rx| ≤ 200ms 属基准误差；持续负值且绝对值
     * 增大说明两端晶振漂移，需要重握手。
     */
    fun delayMs(carMonoMs: Long, phoneMonoNowMs: Long): Long =
        phoneMonoNowMs - carMonoMs - monoOffsetMs

    /** 把车机单调时刻换算成手机墙钟的「产生时刻」（epoch 毫秒）。 */
    fun translateWallClockMs(carMonoMs: Long): Long =
        phoneWallAtBaselineMs + (carMonoMs - carMonoAtBaselineMs)

    /**
     * 最近一次 [annotate] 算出的「产生 → 落盘」延迟（毫秒，**保留符号**，issue #533）。
     *
     * 手机侧 `CarLog rx > 2000ms` 触发现场快照时要读这个值：直接从 `annotate` 带出来，
     * 不必回头解析日志文本。原样返回的分支（无 `[mono]` / 已带 ` rx=`）置 null ——
     * 否则上一行的旧延迟会被算到下一行头上。只在调用 [annotate] 的线程上读写。
     */
    var lastAnnotatedDelayMs: Long? = null
        private set

    /**
     * 给一行 CAR_LOG 补上手机侧可读的时间与延迟。
     *
     * 输入是车机的 `[HH:mm:ss.SSS][I] message [mono=N]`：
     * - 行首时间戳改写为手机墙钟的「产生时刻」—— 只有这样 issue 的复现命令
     *   （外层 − 内嵌）才量的是真实延迟，而不是恒定墙钟差；
     * - 行尾追加 ` rx=<delay>ms`，延迟由单调时钟算，不拿墙钟相减。
     *
     * 老车机（没有 `[mono]`）或行首格式不认识时**原样返回**，绝不猜着改。
     */
    fun annotate(line: String, phoneMonoNowMs: Long): String {
        // issue #533：每次调用先清空，只有真正算出延迟的分支才写入。
        lastAnnotatedDelayMs = null
        // 幂等：已带 ` rx=` 的行原样返回，重复调用不会追加第二个标注（issue #294）。
        if (ANNOTATED.containsMatchIn(line)) return line
        val carMono = CarLogMonoTag.parse(line) ?: return line
        val head = HEAD.find(line) ?: return line
        val delay = delayMs(carMono, phoneMonoNowMs)
        lastAnnotatedDelayMs = delay
        val ts = wallClockFormatter(translateWallClockMs(carMono))
        return "[$ts][${head.groupValues[2]}] ${head.groupValues[3]} rx=${delay}ms"
    }

    /** 握手时打一行基线，现场可据此反推原始车机时间。 */
    fun describe(): String =
        "CarLog clock bridge: carMono=${carMonoAtBaselineMs}ms carWall=${carWallAtBaselineMs}ms " +
            "phoneMono=${phoneMonoAtBaselineMs}ms phoneWall=${phoneWallAtBaselineMs}ms " +
            "monoOffset=${monoOffsetMs}ms wallSkew=${wallSkewMs?.let { "${it}ms" } ?: "NA"}"

    companion object {

        /** 行首契约：`[HH:mm:ss.SSS][I] message`（level 为单字母，message 可含任意字符）。 */
        private val HEAD = Regex("""^\[(\d{2}:\d{2}:\d{2}\.\d{3})]\[([A-Z])] ([\s\S]*)$""")

        /** 已带 ` rx=` 的行（幂等判定；允许负号）。 */
        private val ANNOTATED = Regex("""\[mono=\d+] rx=-?\d+ms\s*$""")

        // 与 FileLog.kt:41 同口径固定 Locale.US：防御性固定数字/符号形态。
        // 实测 ofPattern 用 DecimalStyle.STANDARD，ar-EG 下本就是 ASCII；这里只是
        // 防止未来换 formatter 实现时悄悄漂移（issue #294 评审结论）。
        private val WALL_CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.US)

        /** `HH:mm:ss.SSS`，按手机本地时区渲染（与 FileLog 的格式一致）。 */
        fun formatWallClock(epochMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
            Instant.ofEpochMilli(epochMs).atZone(zone).toLocalTime().format(WALL_CLOCK)

        /**
         * 从握手字段建立基准；车机没提供单调时钟（老版本，字段为 0）时返回 null，
         * 手机侧据此走「原样透传」路径。
         *
         * 只要求 `carMono > 0`：延迟与「产生时刻」都只用单调时钟 + 手机墙钟基线，
         * 车机墙钟缺失（无 RTC 的 ROM）不影响换算，只是 `wallSkew` 记 NA（issue #294）。
         */
        fun fromHandshake(
            carMonoAtHandshakeMs: Long,
            carWallAtHandshakeMs: Long,
            phoneMonoAtHandshakeMs: Long,
            phoneWallAtHandshakeMs: Long,
        ): CarLogClockBridge? {
            if (carMonoAtHandshakeMs <= 0) return null
            return CarLogClockBridge(
                carMonoAtBaselineMs = carMonoAtHandshakeMs,
                carWallAtBaselineMs = carWallAtHandshakeMs,
                phoneMonoAtBaselineMs = phoneMonoAtHandshakeMs,
                phoneWallAtBaselineMs = phoneWallAtHandshakeMs,
            )
        }
    }
}
