package com.dilinkauto.client.service

import com.dilinkauto.protocol.VdDeployOutcome

/**
 * issue #537：Shizuku 未就绪窗口的等待退避状态机（纯逻辑，时钟 / 等待 / 回调全部注入）。
 *
 * 现场 `client.log:33/66/100/134/167/200/234`：19:49:29–19:49:57 连续 7 次
 * `Failed to stage VD server jar … aborting deploy (fail-closed)`，每轮 `outcome == null` 都在
 * [ConnectionService] 直接 `cleanupSession()` 拆掉整条会话（车机 1.5–9 s 后重连再来一轮）。
 * 实际 Shizuku binder 19:50:08 就回来了（19:50:09 又 dead 一次、19:50:10 再 received）。
 *
 * 本类只做时间线决策：
 *  - `WAIT_AND_RETRY`：进入「等待 Shizuku」状态，间隔 1s → 2s → 4s → 8s 翻倍（单次上限 15s），
 *    总等待预算 60s；预算耗尽返回 [Result.FailedClosed]（调用方仍 fail-closed 拆会话，不无限挂住）；
 *  - `FAIL_CLOSED`：确定性失败（Shizuku 仍可用时的暂存校验 / SHA-256 / 参数 / 启动失败）立即返回；
 *  - `SUCCESS`：结束。
 *
 * 单测通过注入 [clockMs] 与 [sleep] 驱动虚拟时间线，不做真实等待。
 */
internal class ShizukuWaitRetry(
    private val clockMs: () -> Long,
    private val sleep: suspend (Long) -> Unit,
    private val onWait: (waitMs: Long, waitNo: Int, waitedMs: Long) -> Unit = { _, _, _ -> },
    private val baseDelayMs: Long = DEFAULT_BASE_DELAY_MS,
    private val maxDelayMs: Long = DEFAULT_MAX_DELAY_MS,
    private val maxTotalWaitMs: Long = DEFAULT_MAX_TOTAL_WAIT_MS,
) {
    init {
        require(baseDelayMs > 0) { "baseDelayMs must be positive: $baseDelayMs" }
        require(maxDelayMs >= baseDelayMs) { "maxDelayMs ($maxDelayMs) must be >= baseDelayMs ($baseDelayMs)" }
        require(maxTotalWaitMs >= 0) { "maxTotalWaitMs must be non-negative: $maxTotalWaitMs" }
    }

    /** 单次尝试的判定结果（由调用方的部署步骤给出）。 */
    enum class Step {
        SUCCESS,
        WAIT_AND_RETRY,
        FAIL_CLOSED,
    }

    /** [run] 的终态；[attempts] 含首次尝试，[waitCount] 是真正睡过的等待次数。 */
    sealed interface Result {
        val attempts: Int
        val waitedMs: Long
        val waitCount: Int

        data class Succeeded(
            override val attempts: Int,
            override val waitedMs: Long,
            override val waitCount: Int,
        ) : Result

        /** 调用方步骤明确判定为确定性失败（Shizuku 仍可用时的校验/启动失败 → fail-closed）。 */
        data class FailedClosed(
            override val attempts: Int,
            override val waitedMs: Long,
            override val waitCount: Int,
        ) : Result

        /** 等待预算耗尽（Shizuku 始终未回来）→ 调用方仍须 fail-closed 拆会话。 */
        data class WaitBudgetExhausted(
            override val attempts: Int,
            override val waitedMs: Long,
            override val waitCount: Int,
        ) : Result
    }

    /**
     * 反复执行 [step] 直到 `SUCCESS` / `FAIL_CLOSED` / 等待预算耗尽。
     *
     * 预算用注入时钟度量（`elapsed = clockMs() - startedAt`）：单测里 fake sleep 推进 fake clock
     * 即得到与实机一致的时间线。若下一次等待会让 `elapsed + delay > maxTotalWaitMs`，
     * 不再睡这一段，直接返回 [Result.WaitBudgetExhausted]（由调用方 fail-closed 拆会话）。
     */
    suspend fun run(step: suspend (attempt: Int) -> Step): Result {
        val startedAt = clockMs()
        var attempts = 0
        var waitCount = 0
        var waitedMs = 0L
        var result: Result? = null
        while (result == null) {
            attempts++
            when (step(attempts)) {
                Step.SUCCESS -> result = Result.Succeeded(attempts, waitedMs, waitCount)
                Step.FAIL_CLOSED -> result = Result.FailedClosed(attempts, waitedMs, waitCount)
                Step.WAIT_AND_RETRY -> {
                    val elapsed = (clockMs() - startedAt).coerceAtLeast(0L)
                    val delayMs = waitDelayMs(waitCount)
                    if (elapsed + delayMs > maxTotalWaitMs) {
                        result = Result.WaitBudgetExhausted(attempts, waitedMs, waitCount)
                    } else {
                        waitCount++
                        waitedMs = elapsed + delayMs
                        onWait(delayMs, waitCount, waitedMs)
                        sleep(delayMs)
                    }
                }
            }
        }
        return checkNotNull(result)
    }

    /** 第 [waitIndex]（从 0 起）次等待的时长：base × 2^n，封顶 [maxDelayMs]。 */
    fun waitDelayMs(waitIndex: Int): Long {
        val shift = waitIndex.coerceIn(0, MAX_DOUBLINGS)
        val doubled = if (baseDelayMs > (Long.MAX_VALUE shr shift)) Long.MAX_VALUE else baseDelayMs shl shift
        return minOf(maxDelayMs, doubled)
    }

    companion object {
        const val DEFAULT_BASE_DELAY_MS = 1_000L
        const val DEFAULT_MAX_DELAY_MS = 15_000L
        const val DEFAULT_MAX_TOTAL_WAIT_MS = 60_000L
        private const val MAX_DOUBLINGS = 20
    }
}

/**
 * issue #537：部署失败后「等待 Shizuku」还是「确定性 fail-closed」的纯判定。
 *
 * - Shizuku 此刻仍可用（[shizukuReadyNow] = true）：暂存 / 校验 / 启动失败是确定性失败，
 *   保持原 fail-closed 行为立即拆会话；
 * - Shizuku 已不可用（binder dead / 服务未就绪）：不把 dead 当终态（候选 C），
 *   交给 [ShizukuWaitRetry] 退避后重试。
 */
internal fun shizukuFailureStep(shizukuReadyNow: Boolean): ShizukuWaitRetry.Step =
    if (shizukuReadyNow) ShizukuWaitRetry.Step.FAIL_CLOSED else ShizukuWaitRetry.Step.WAIT_AND_RETRY

/**
 * issue #537 第三代：单会话内的 Shizuku 部署循环（抽出供纯 JVM 测试直接驱动生产步骤）。
 * 未就绪（binder 不存活或未授权）时只返回 `WAIT_AND_RETRY`，不调用 [deploy]；只有 [onDeployFailure]
 * 明确返回 `FAIL_CLOSED`（或预算耗尽由外层处理）才允许调用方拆会话。
 */
internal suspend fun runShizukuDeployLoop(
    retry: ShizukuWaitRetry,
    isDeployReady: () -> Boolean,
    deploy: suspend () -> VdDeployOutcome?,
    onDeployFailure: (outcome: VdDeployOutcome?, attempt: Int) -> ShizukuWaitRetry.Step,
    onLaunched: (VdDeployOutcome) -> Unit,
): ShizukuWaitRetry.Result = retry.run { attempt ->
    if (!isDeployReady()) return@run ShizukuWaitRetry.Step.WAIT_AND_RETRY

    val outcome = deploy()
    if (outcome == null || !outcome.launched) {
        return@run onDeployFailure(outcome, attempt)
    }
    onLaunched(outcome)
    ShizukuWaitRetry.Step.SUCCESS
}
