package com.dilinkauto.client.service

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 握手阶段车机版本落后自动推送的纯判定单测（issue #392）。
 *
 * 覆盖 8 个分支：DISABLED / STREAMING / CAR_VERSION_UNKNOWN / CAR_CURRENT /
 * APK_MISSING / IN_FLIGHT / COOLDOWN / TRIGGER，以及版本比较与冷却边界。
 */
class CarAutoUpdatePolicyTest {

    private val now = 1_800_000_000_000L
    private val phone = "20261225-2359"
    private val carOld = "20261225-2007"
    private val carNew = "20261226-0100"

    private fun decide(
        enabled: Boolean = true,
        streaming: Boolean = false,
        phoneVersionName: String = phone,
        carVersionName: String = carOld,
        embeddedApkExists: Boolean = true,
        installInFlight: Boolean = false,
        nowMs: Long = now,
        lastAttemptAtMs: Long = 0L,
    ): CarAutoUpdateDecision = CarAutoUpdatePolicy.decide(
        enabled = enabled,
        streaming = streaming,
        phoneVersionName = phoneVersionName,
        carVersionName = carVersionName,
        embeddedApkExists = embeddedApkExists,
        installInFlight = installInFlight,
        nowMs = nowMs,
        lastAttemptAtMs = lastAttemptAtMs,
    )

    @Test
    fun `disabled switch never triggers`() {
        assertEquals(CarAutoUpdateDecision.DISABLED, decide(enabled = false))
        // 开关关闭时优先于其它条件（默认关，PIPE-FLAG-001）
        assertEquals(
            CarAutoUpdateDecision.DISABLED,
            decide(enabled = false, streaming = true, embeddedApkExists = false)
        )
    }

    @Test
    fun `never installs mid-stream on a rotation re-handshake`() {
        assertEquals(CarAutoUpdateDecision.STREAMING, decide(streaming = true))
    }

    @Test
    fun `unknown version is skipped instead of guessed`() {
        assertEquals(CarAutoUpdateDecision.CAR_VERSION_UNKNOWN, decide(carVersionName = ""))
        assertEquals(CarAutoUpdateDecision.CAR_VERSION_UNKNOWN, decide(phoneVersionName = " "))
    }

    @Test
    fun `only a strictly older car triggers`() {
        assertEquals(CarAutoUpdateDecision.TRIGGER, decide(carVersionName = carOld))
        assertEquals(CarAutoUpdateDecision.CAR_CURRENT, decide(carVersionName = phone))
        assertEquals(CarAutoUpdateDecision.CAR_CURRENT, decide(carVersionName = carNew))
        // 历史语义化版本同样按 compareVersions 口径比较
        assertEquals(
            CarAutoUpdateDecision.TRIGGER,
            decide(phoneVersionName = "0.18.0", carVersionName = "0.17.0")
        )
        // release 版严格新于同 base 的 dev 版；反过来则视为车机更新
        assertEquals(
            CarAutoUpdateDecision.TRIGGER,
            decide(phoneVersionName = "0.17.0", carVersionName = "0.17.0-dev")
        )
        assertEquals(
            CarAutoUpdateDecision.CAR_CURRENT,
            decide(phoneVersionName = "0.17.0-dev", carVersionName = "0.17.0")
        )
    }

    @Test
    fun `missing embedded apk or in-flight install blocks the trigger`() {
        assertEquals(CarAutoUpdateDecision.APK_MISSING, decide(embeddedApkExists = false))
        assertEquals(CarAutoUpdateDecision.IN_FLIGHT, decide(installInFlight = true))
    }

    @Test
    fun `cooldown blocks retry loop within five minutes`() {
        val cooldown = CarAutoUpdatePolicy.FAILURE_COOLDOWN_MS
        assertEquals(CarAutoUpdateDecision.COOLDOWN, decide(lastAttemptAtMs = now - 1L))
        assertEquals(CarAutoUpdateDecision.COOLDOWN, decide(lastAttemptAtMs = now - (cooldown - 1L)))
        // 边界：满 5 分钟即可再次尝试；从未尝试过（0）不受冷却
        assertEquals(CarAutoUpdateDecision.TRIGGER, decide(lastAttemptAtMs = now - cooldown))
        assertEquals(CarAutoUpdateDecision.TRIGGER, decide(lastAttemptAtMs = 0L))
        // 时钟回拨（now < lastAttempt）保守判冷却，避免回拨后紧循环
        assertEquals(CarAutoUpdateDecision.COOLDOWN, decide(lastAttemptAtMs = now + 60_000L))
    }
}
