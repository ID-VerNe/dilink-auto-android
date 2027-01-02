package com.dilinkauto.client.service

import com.dilinkauto.protocol.PairingChallenge
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong

/**
 * [PairingApprovalCoordinator] 状态机、倒计时截止时间与过期保留提示回归测试。
 */
class PairingApprovalCoordinatorTest {

    private val fakeClock = AtomicLong(10_000L)

    @Before
    fun setUp() {
        PairingApprovalCoordinator.resetForTesting()
        PairingApprovalCoordinator.clockElapsedMsProvider = { fakeClock.get() }
        PairingApprovalCoordinator.timeoutMsOverride = 120L
    }

    @After
    fun tearDown() {
        PairingApprovalCoordinator.resetForTesting()
    }

    @Test
    fun approve_resolvesTrueAndClearsPromptState() = runBlocking {
        val fp = "a".repeat(64)
        val deferred = async {
            PairingApprovalCoordinator.requestApproval(
                PairingChallenge(
                    peerFingerprintSha256 = fp,
                    sasCode = "482915",
                    deviceName = "BYD Han",
                ),
            )
        }
        delay(20)

        val prompt = PairingApprovalCoordinator.promptState.value
        assertNotNull(prompt)
        assertEquals(PairingOutcome.PENDING, prompt!!.outcome)
        assertEquals(10_120L, prompt.deadlineElapsedMs)
        assertEquals(120L, prompt.timeoutMs)

        PairingApprovalCoordinator.resolve(fp, approved = true)
        assertTrue(deferred.await())
        assertNull(PairingApprovalCoordinator.promptState.value)
        assertNull(PairingApprovalCoordinator.pendingRequest.value)
    }

    @Test
    fun decline_resolvesFalseAndClearsPromptState() = runBlocking {
        val fp = "b".repeat(64)
        val deferred = async {
            PairingApprovalCoordinator.requestApproval(
                PairingChallenge(
                    peerFingerprintSha256 = fp,
                    sasCode = "112233",
                    deviceName = "BYD Seal",
                ),
            )
        }
        delay(20)

        PairingApprovalCoordinator.resolve(fp, approved = false)
        assertFalse(deferred.await())
        assertNull(PairingApprovalCoordinator.promptState.value)
    }

    @Test
    fun timeout_resolvesFalseAndRetainsExpiredStateUntilDismissed() = runBlocking {
        val approved = PairingApprovalCoordinator.requestApproval(
            PairingChallenge(
                peerFingerprintSha256 = "c".repeat(64),
                sasCode = "987654",
                deviceName = "BYD Tang",
            ),
        )
        assertFalse("超时必须 fail-closed 返回 false", approved)
        assertNull("超时后 pendingRequest 应清空", PairingApprovalCoordinator.pendingRequest.value)

        val expired = PairingApprovalCoordinator.promptState.value
        assertNotNull("超时后应保留过期提示供用户可见", expired)
        assertEquals(PairingOutcome.EXPIRED, expired!!.outcome)
        assertEquals("BYD Tang", expired.challenge.deviceName)

        PairingApprovalCoordinator.dismissExpired()
        assertNull("点击关闭后应清空过期提示", PairingApprovalCoordinator.promptState.value)
    }
}
