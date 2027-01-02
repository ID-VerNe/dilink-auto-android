package com.dilinkauto.client.service

import com.dilinkauto.protocol.PairingChallenge
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [PairingApprovalCoordinator.requestApprovalOutcome] 审批结果（批准/拒绝/超时）单元测试。
 */
class PairingApprovalCoordinatorTest {

    private fun sampleChallenge(fp: String = "0123456789abcdef".repeat(4)) = PairingChallenge(
        peerFingerprintSha256 = fp,
        sasCode = "123456",
        deviceName = "DesktopTest",
    )

    @Test
    fun `用户批准时返回 APPROVED 并清空挂起请求`() = runBlocking {
        val challenge = sampleChallenge("a".repeat(64))
        val deferred = async {
            PairingApprovalCoordinator.requestApprovalOutcome(challenge, timeoutMs = 2_000L)
        }
        delay(20)
        assertEquals(challenge, PairingApprovalCoordinator.pendingRequest.value)

        PairingApprovalCoordinator.resolve(challenge.peerFingerprintSha256, approved = true)
        assertEquals(PairingApprovalOutcome.APPROVED, deferred.await())
        assertNull(PairingApprovalCoordinator.pendingRequest.value)
    }

    @Test
    fun `用户拒绝时返回 DECLINED 并清空挂起请求`() = runBlocking {
        val challenge = sampleChallenge("b".repeat(64))
        val deferred = async {
            PairingApprovalCoordinator.requestApprovalOutcome(challenge, timeoutMs = 2_000L)
        }
        delay(20)
        assertEquals(challenge, PairingApprovalCoordinator.pendingRequest.value)

        PairingApprovalCoordinator.resolve(challenge.peerFingerprintSha256, approved = false)
        assertEquals(PairingApprovalOutcome.DECLINED, deferred.await())
        assertNull(PairingApprovalCoordinator.pendingRequest.value)
    }

    @Test
    fun `超时未确认时返回 TIMED_OUT 并清空挂起请求`() = runBlocking {
        val challenge = sampleChallenge("c".repeat(64))
        val outcome = PairingApprovalCoordinator.requestApprovalOutcome(challenge, timeoutMs = 50L)
        assertEquals(PairingApprovalOutcome.TIMED_OUT, outcome)
        assertNull(PairingApprovalCoordinator.pendingRequest.value)
    }
}
