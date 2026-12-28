package com.dilinkauto.client.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 源码级钉子（issue #392）：把握手自动推送车机包的接线固定住。
 *
 * 纯判定由 [CarAutoUpdatePolicyTest] 覆盖；这里只钉「副作用代码有没有真的按判定接线」：
 * 开关默认关、只在初始握手入口判定、触发时先记冷却再推装再断开会话、不与手动安装并发。
 */
class CarAutoUpdateWiringTest {

    private val service = sourceOf("app-client/src/main/java/com/dilinkauto/client/service/ConnectionService.kt")
    private val prefs = sourceOf("protocol-core/src/main/java/com/dilinkauto/protocol/AppPrefs.kt")
    private val flags = sourceOf("docs/FLAGS.md")

    private val handshake = service.substringAfter("private fun handleHandshake(request: HandshakeRequest)")
        .substringBefore("private fun handleCarAutoUpdate(")
    private val autoUpdate = service.substringAfter("private fun handleCarAutoUpdate(")
        .substringBefore("private fun syncLogToggle(")

    @Test
    fun `handleHandshake consults the policy right after protocol validation and before building a VD`() {
        val gate = "if (handleCarAutoUpdate(request, conn)) return"
        assertTrue("handleHandshake 入口必须调用 handleCarAutoUpdate 判定", handshake.contains(gate))
        val gateAt = handshake.indexOf(gate)
        assertTrue(
            // issue #538-b：原锚点 resetCleanupGuard() 已随按代际一次性放行的 SessionCleanupGate 删除。
            "必须在建 VD / 发握手响应之前判定（触发时直接结束握手）",
            gateAt < handshake.indexOf("synchronized(vdLock)") &&
                gateAt < handshake.indexOf("ControlMsg.HANDSHAKE_RESPONSE"),
        )
        assertTrue("判定函数必须调用纯策略 CarAutoUpdatePolicy.decide", autoUpdate.contains("CarAutoUpdatePolicy.decide("))
        assertTrue("传入手机端版本 BuildConfig.VERSION_NAME", autoUpdate.contains("phoneVersionName = BuildConfig.VERSION_NAME"))
        assertTrue("读车机握手上报的 request.appVersionName", autoUpdate.contains("carVersionName = request.appVersionName"))
    }

    @Test
    fun `switch is read with default off and registered in FLAGS`() {
        assertTrue(
            "开关必须从 prefs 读取且默认 false（PIPE-FLAG-001）",
            autoUpdate.contains("getBoolean(AppPrefs.CAR_AUTO_UPDATE, false)"),
        )
        assertTrue("协议层 prefs 契约必须有 CAR_AUTO_UPDATE 键", prefs.contains("const val CAR_AUTO_UPDATE = \"car_auto_update\""))
        assertTrue(
            "docs/FLAGS.md 必须登记 car_auto_update（默认 off）",
            Regex("""\|\s*car_auto_update\s*\|\s*ID-VerNe\s*\|\s*#392\s*\|\s*2027-02-23\s*\|\s*off\s*\|\s*active\s*\|""")
                .containsMatchIn(flags),
        )
    }

    @Test
    fun `mid-stream sessions and in-flight installs are excluded by the policy inputs`() {
        assertTrue(
            "流式会话中途（含旋转重握手）不能触发：streaming 取自会话状态",
            autoUpdate.contains("streaming = _serviceState.value == State.STREAMING"),
        )
        assertTrue(
            "已有安装在进行时不并发：读取 CarAppInstallHost.installInFlight",
            autoUpdate.contains("installInFlight = carAppInstallHost.installInFlight.get()"),
        )
        assertTrue(
            "内嵌车机包不存在时不触发",
            autoUpdate.contains("embeddedApkExists = java.io.File(filesDir, \"app-server.apk\").exists()"),
        )
    }

    @Test
    fun `trigger records the cooldown first then installs with the car ip and disconnects the session`() {
        assertTrue("只有 TRIGGER 才执行副作用", autoUpdate.contains("if (decision != CarAutoUpdateDecision.TRIGGER)"))
        val stampAt = autoUpdate.indexOf("carAutoUpdateLastAttemptAtMs = now")
        val installAt = autoUpdate.indexOf("carAppInstallHost.installCarApp(carIp)")
        val cleanupAt = autoUpdate.indexOf("cleanupSession()")
        assertTrue("触发时必须记录冷却时间戳", stampAt >= 0)
        assertTrue("触发时必须调用 CarAppInstallHost.installCarApp(carIp)", installAt >= 0)
        assertTrue("触发后必须 cleanupSession() 断开会话让车机重连", cleanupAt >= 0)
        assertTrue("先记冷却再推装，避免并发握手在安装完成前重复触发", stampAt < installAt)
        assertTrue("推装后再断开会话（须在清理 controlConnection 之前用对端 IP 快照）", installAt < cleanupAt)
        assertTrue("车机 IP 取自控制连接对端地址快照", autoUpdate.contains("val carIp = conn.remoteAddress"))
        assertTrue("触发后直接结束握手，不再发握手响应/建 VD", autoUpdate.contains("return true"))
    }

    @Test
    fun `old UPDATING_CAR message is not resurrected`() {
        assertFalse("不恢复 UPDATING_CAR（协议不改）", service.contains("UPDATING_CAR"))
    }

    /** Gradle 测试工作目录不保证是仓库根，向上找到含源文件的目录。 */
    private fun sourceOf(relativePath: String): String {
        var dir: File? = File(".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
        }
        error("找不到 $relativePath —— 测试工作目录：${File(".").absolutePath}")
    }
}
