package com.dilinkauto.server.service

import com.dilinkauto.protocol.VdDeploy
import com.dilinkauto.protocol.adb.UsbAdbConnection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 校验 [CarAdbTracker.executeAdb] 的返回值语义与探针回显处理（issue #116）。
 */
class CarAdbTrackerTest {

    private class FakeUsbAdbConnection(
        var isConn: Boolean = true,
        var shellOutput: String? = null,
        var noWaitRc: Int = 0,
    ) : UsbAdbConnection(null) {
        var lastShellCommand: String? = null
        var lastShellNoWaitCommand: String? = null
        var withInputOutput: String? = null
        var lastWithInputCommand: String? = null
        var lastWithInputData: ByteArray? = null

        override fun isConnected(): Boolean = isConn

        override fun shell(command: String?): String? {
            lastShellCommand = command
            return shellOutput
        }

        override fun shellNoWait(command: String?): Int {
            lastShellNoWaitCommand = command
            return noWaitRc
        }

        override fun shellWithInput(command: String?, input: ByteArray?): String? {
            lastWithInputCommand = command
            lastWithInputData = input
            return withInputOutput
        }
    }

    /** 脚本化 TCP ADB 连接：记录命令与输出，用于覆盖 TCP 分支的 marker 判定（issue #470）。 */
    private class FakeTcpAdbConnection(
        var shellOutput: String? = "",
        var shellRc: Int = 0,
        var withInputOutput: String? = null,
        var withInputRc: Int = 0,
    ) : com.dilinkauto.protocol.adb.TcpAdbConnection("127.0.0.1", 0, java.io.File(".")) {
        var lastCommand: String? = null
        var lastWithInputCommand: String? = null
        var lastWithInputData: ByteArray? = null

        override fun connect(): Boolean = true

        override fun shell(command: String, outputSink: StringBuilder?): Int {
            lastCommand = command
            if (shellRc == 0 && shellOutput != null) outputSink?.append(shellOutput)
            return shellRc
        }

        override fun shellWithInput(
            command: String,
            input: ByteArray,
            outputSink: StringBuilder?,
            timeoutMs: Long,
        ): Int {
            lastWithInputCommand = command
            lastWithInputData = input
            if (withInputRc == 0 && withInputOutput != null) outputSink?.append(withInputOutput)
            return withInputRc
        }

        override fun close() = Unit
    }

    private fun attachTcp(tracker: CarAdbTracker, fake: FakeTcpAdbConnection) {
        val controller = com.dilinkauto.server.adb.RemoteAdbController(
            phoneHost = "127.0.0.1",
            adbPort = 0,
            virtualDisplayId = -1,
            keyDir = java.io.File("."),
            connectionFactory = { _, _, _ -> fake },
        )
        check(controller.connect())
        tracker.adbController = controller
    }

    private fun createTracker(): CarAdbTracker {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe")
        field.isAccessible = true
        val unsafe = field.get(null)
        val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return allocateInstance.invoke(unsafe, CarAdbTracker::class.java) as CarAdbTracker
    }

    @Test
    fun executeAdb_probeExitCodeCommand_alive_returnsTrue() {
        val tracker = createTracker()
        val fakeUsb = FakeUsbAdbConnection(isConn = true, shellOutput = "Y\n")
        tracker.usbAdb = fakeUsb

        val result = tracker.executeAdb(VdDeploy.PROBE_EXIT_CODE_COMMAND, noWait = false)
        assertTrue("探针回显存活时必须返回 true", result)
        assertEquals("PROBE_EXIT_CODE_COMMAND 必须转换为带回显的 PROBE_COMMAND", VdDeploy.PROBE_COMMAND, fakeUsb.lastShellCommand)
    }

    @Test
    fun executeAdb_probeExitCodeCommand_gone_returnsFalse() {
        val tracker = createTracker()
        val fakeUsb = FakeUsbAdbConnection(isConn = true, shellOutput = "N\n")
        tracker.usbAdb = fakeUsb

        val result = tracker.executeAdb(VdDeploy.PROBE_EXIT_CODE_COMMAND, noWait = false)
        assertFalse("探针回显消亡时必须返回 false（以便 vdAwaitExit 放行而非卡死 15 秒）", result)
        assertEquals(VdDeploy.PROBE_COMMAND, fakeUsb.lastShellCommand)
    }

    @Test
    fun executeAdb_probeCommand_alive_returnsTrue() {
        val tracker = createTracker()
        val fakeUsb = FakeUsbAdbConnection(isConn = true, shellOutput = "Y\n")
        tracker.usbAdb = fakeUsb

        val result = tracker.executeAdb(VdDeploy.PROBE_COMMAND, noWait = false)
        assertTrue(result)
        assertEquals(VdDeploy.PROBE_COMMAND, fakeUsb.lastShellCommand)
    }

    @Test
    fun executeAdb_probeCommand_gone_returnsFalse() {
        val tracker = createTracker()
        val fakeUsb = FakeUsbAdbConnection(isConn = true, shellOutput = "N\n")
        tracker.usbAdb = fakeUsb

        val result = tracker.executeAdb(VdDeploy.PROBE_COMMAND, noWait = false)
        assertFalse(result)
    }

    @Test
    fun executeAdb_shellFailure_returnsFalse() {
        val tracker = createTracker()
        val fakeUsb = FakeUsbAdbConnection(isConn = true, shellOutput = null)
        tracker.usbAdb = fakeUsb

        val result = tracker.executeAdb(VdDeploy.PROBE_EXIT_CODE_COMMAND, noWait = false)
        assertFalse("底层 shell 执行失败（返回 null）时必须返回 false", result)
    }

    @Test
    fun executeAdb_normalSyncCommand_success_returnsTrue() {
        val tracker = createTracker()
        val fakeUsb = FakeUsbAdbConnection(isConn = true, shellOutput = "")
        tracker.usbAdb = fakeUsb

        val result = tracker.executeAdb("touch /sdcard/DiLinkAuto/stop-request", noWait = false)
        assertTrue("常规同步命令成功执行应返回 true", result)
        assertEquals("touch /sdcard/DiLinkAuto/stop-request", fakeUsb.lastShellCommand)
    }

    @Test
    fun executeAdb_normalSyncCommand_failure_returnsFalse() {
        val tracker = createTracker()
        val fakeUsb = FakeUsbAdbConnection(isConn = true, shellOutput = null)
        tracker.usbAdb = fakeUsb

        val result = tracker.executeAdb("touch /sdcard/DiLinkAuto/stop-request", noWait = false)
        assertFalse("常规同步命令底层失败应返回 false", result)
    }

    @Test
    fun executeAdb_noWait_success_returnsTrue() {
        val tracker = createTracker()
        val fakeUsb = FakeUsbAdbConnection(isConn = true, noWaitRc = 1)
        tracker.usbAdb = fakeUsb

        val result = tracker.executeAdb("app_process ...", noWait = true)
        assertTrue(result)
        assertEquals("app_process ...", fakeUsb.lastShellNoWaitCommand)
    }

    @Test
    fun executeAdb_noWait_failure_returnsFalse() {
        val tracker = createTracker()
        val fakeUsb = FakeUsbAdbConnection(isConn = true, noWaitRc = -1)
        tracker.usbAdb = fakeUsb

        val result = tracker.executeAdb("app_process ...", noWait = true)
        assertFalse(result)
    }

    @Test
    fun executeAdb_notConnected_returnsFalse() {
        val tracker = createTracker()
        assertFalse(tracker.executeAdb("echo hi", noWait = false))
    }

    // ---- issue #470：TCP 分支 marker 判定（旧实现把 transport 成功当校验成功 = fail-open）----

    @Test
    fun executeAdb_tcpVerifyMissingMarker_returnsFalse() {
        val tracker = createTracker()
        val fake = FakeTcpAdbConnection(shellOutput = "")
        attachTcp(tracker, fake)
        val sha = "a".repeat(64)

        val result = tracker.executeAdb(VdDeploy.verifyJarSha256Command(sha), noWait = false)
        assertFalse("TCP 分支输出缺 VD_VERIFY_OK 必须返回 false（fail-closed）", result)
        assertTrue("必须真正下发 verify 命令", fake.lastCommand!!.contains(VdDeploy.VERIFY_OK_MARKER))
    }

    @Test
    fun executeAdb_tcpVerifyWithMarker_returnsTrue() {
        val tracker = createTracker()
        val fake = FakeTcpAdbConnection(shellOutput = "${VdDeploy.VERIFY_OK_MARKER}\n")
        attachTcp(tracker, fake)
        val sha = "a".repeat(64)

        val result = tracker.executeAdb(VdDeploy.verifyJarSha256Command(sha), noWait = false)
        assertTrue("输出尾部带 VD_VERIFY_OK 必须返回 true", result)
    }

    @Test
    fun executeAdb_tcpStageMissingMarker_returnsFalse() {
        val tracker = createTracker()
        val fake = FakeTcpAdbConnection(shellOutput = "some error output\n")
        attachTcp(tracker, fake)

        val result =
            tracker.executeAdb(
                VdDeploy.stageJarFromStdinCommand("b".repeat(64), exactBytes = 8),
                noWait = false,
            )
        assertFalse("TCP 分支输出缺 VD_STAGE_OK 必须返回 false", result)
    }

    @Test
    fun executeAdb_tcpProbe_usesEchoProbeAndParsesYorN() {
        val tracker = createTracker()
        val alive = FakeTcpAdbConnection(shellOutput = "Y\n")
        attachTcp(tracker, alive)
        assertTrue("TCP 探针 Y 必须返回 true", tracker.executeAdb(VdDeploy.PROBE_EXIT_CODE_COMMAND, noWait = false))
        assertEquals("TCP 探针必须映射为带回显的 PROBE_COMMAND", VdDeploy.PROBE_COMMAND, alive.lastCommand)

        val gone = FakeTcpAdbConnection(shellOutput = "N\n")
        val tracker2 = createTracker()
        attachTcp(tracker2, gone)
        assertFalse("TCP 探针 N 必须返回 false", tracker2.executeAdb(VdDeploy.PROBE_EXIT_CODE_COMMAND, noWait = false))
    }

    @Test
    fun executeAdb_tcpTransportFailure_returnsFalseAndMarksDisconnected() {
        val tracker = createTracker()
        val fake = FakeTcpAdbConnection(shellRc = -1, shellOutput = null)
        attachTcp(tracker, fake)

        val result = tracker.executeAdb("echo hi", noWait = false)
        assertFalse("TCP 传输层失败必须返回 false", result)
        assertFalse("TCP 传输层失败必须清 isConnected", tracker.adbController!!.isConnected)
    }

    @Test
    fun executeAdbWithInput_tcp_requiresStageOkMarker() {
        val tracker = createTracker()
        val ok = FakeTcpAdbConnection(withInputOutput = "junk\n${VdDeploy.STAGE_OK_MARKER}\n")
        attachTcp(tracker, ok)
        val data = byteArrayOf(1, 2, 3)

        assertTrue("TCP 暂存输出带 VD_STAGE_OK 必须返回 true", tracker.executeAdbWithInput("head -c 3 > /tmp/x", data))
        assertEquals("必须把字节原样交给传输层", 3, ok.lastWithInputData!!.size)

        val missing = FakeTcpAdbConnection(withInputOutput = "no marker\n")
        val tracker2 = createTracker()
        attachTcp(tracker2, missing)
        assertFalse("TCP 暂存输出缺 VD_STAGE_OK 必须返回 false", tracker2.executeAdbWithInput("head -c 3 > /tmp/x", data))

        val transportFail = FakeTcpAdbConnection(withInputRc = -1, withInputOutput = null)
        val tracker3 = createTracker()
        attachTcp(tracker3, transportFail)
        assertFalse("TCP 暂存传输失败必须返回 false", tracker3.executeAdbWithInput("head -c 3 > /tmp/x", data))
    }

    @Test
    fun executeAdbWithInput_usb_requiresStageOkMarker() {
        val tracker = createTracker()
        val fake = UsbFakeForInput(withInputOutput = "${VdDeploy.STAGE_OK_MARKER}\n")
        tracker.usbAdb = fake
        assertTrue(
            "USB 暂存输出带 VD_STAGE_OK 必须返回 true",
            tracker.executeAdbWithInput("head -c 2 > /tmp/x", byteArrayOf(1, 2)),
        )

        val tracker2 = createTracker()
        val missing = UsbFakeForInput(withInputOutput = "")
        tracker2.usbAdb = missing
        assertFalse(
            "USB 暂存输出缺 VD_STAGE_OK 必须返回 false",
            tracker2.executeAdbWithInput("head -c 2 > /tmp/x", byteArrayOf(1, 2)),
        )

        val tracker3 = createTracker()
        val failed = UsbFakeForInput(withInputOutput = null)
        tracker3.usbAdb = failed
        assertFalse(
            "USB 暂存 shellWithInput 返回 null 必须返回 false",
            tracker3.executeAdbWithInput("head -c 2 > /tmp/x", byteArrayOf(1, 2)),
        )
    }

    private class UsbFakeForInput(var withInputOutput: String?) : UsbAdbConnection(null) {
        override fun isConnected(): Boolean = true

        override fun shellWithInput(command: String?, input: ByteArray?): String? = withInputOutput
    }
}
