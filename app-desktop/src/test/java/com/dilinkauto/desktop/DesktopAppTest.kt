package com.dilinkauto.desktop

import com.dilinkauto.desktop.config.DesktopSettings
import com.dilinkauto.desktop.config.DesktopSettingsStore
import com.dilinkauto.desktop.deploy.AdbDeployer
import com.dilinkauto.desktop.deploy.AdbRunner
import com.dilinkauto.desktop.log.DesktopLog
import com.dilinkauto.protocol.CONNECTION_METHOD_SHIZUKU
import com.dilinkauto.protocol.CONNECTION_METHOD_USB_ADB
import com.dilinkauto.protocol.Channel
import com.dilinkauto.protocol.Connection
import com.dilinkauto.protocol.ControlMsg
import com.dilinkauto.protocol.ControlTlsConfig
import com.dilinkauto.protocol.HandshakeResponse
import com.dilinkauto.protocol.InMemoryTrustedPeerStore
import com.dilinkauto.protocol.Ports
import com.dilinkauto.protocol.SelfSignedCertGenerator
import com.dilinkauto.protocol.TlsIdentity
import com.dilinkauto.protocol.VdDeploy
import com.dilinkauto.protocol.VdDeployArgs
import com.dilinkauto.protocol.VdLifecycle
import com.dilinkauto.protocol.VdSessionAuth
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.Closeable
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.channels.ClosedChannelException
import java.nio.channels.ServerSocketChannel
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList

/**
 * [DesktopApp] 的会话生命周期测试（audit WIN-15 ①）。
 *
 * 这是会话生命周期语义的回归防线：
 *  - [DesktopApp.stop] 必须**可等待**（WIN-03）：调用方紧接着 exitProcess，
 *    异步提交会把收尾截断；
 *  - 会话结束（关窗）信号只由**未被下一代顶替**的那一代发出（WIN-04）：否则
 *    "应用并重连"会先结束旧代，旧代的结束信号把窗口误关掉；
 *  - 部署失败必须**终止会话**而不是静默挂着（WIN-06）：可观测信号是状态落到
 *    DISCONNECTED；
 *  - 启动失败（连接被拒/部署失败）**不关窗**（2026-10-09 真机）：从未到过
 *    STREAMING 的会话断开时窗口保留 —— 否则双击 exe 时手机端未启动，3 秒即
 *    整窗退出，形同闪退；只有**到过 STREAMING** 的会话断开才自动关窗。
 *
 * 不依赖真实设备：用"不可达端口"模拟连接失败、用"只接不回"的假服务器模拟挂住、
 * 用"无 Shizuku"的假手机驱动部署失败路径、用"VD 已就绪"的假手机驱动 STREAMING
 * 路径。所有用例都在真 TCP（127.0.0.1）上跑。
 */
class DesktopAppTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // ─── 用例 ───

    @Test
    fun `启动失败连接被拒时不关窗但会话状态落到已断开`() {
        val app = newApp(freePort())
        try {
            app.start()
            val session = awaitSession(app)

            // 端口无人监听 → 连接立即失败 → 会话收尾。会话必须终止且**可观测**
            // （WIN-06：状态落 DISCONNECTED），但不得自动关窗 —— 从未到过
            // STREAMING 的会话关窗 = 双击 exe 3 秒即整窗退出（2026-10-09 真机实测），
            // 窗口要留给用户点「应用并重连」。
            awaitCondition("会话状态落到 DISCONNECTED") {
                session.state.value == SessionState.DISCONNECTED
            }
            assertFalse("启动失败的会话不得触发自动关窗", session.sessionEnded.value)
            assertSame("未被顶替时 session 应保持为这一代", session, app.session.value)
        } finally {
            app.stop()
        }
    }

    @Test
    fun `应用并重连时被顶替的旧代不发出结束信号`() {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val videoPort = freePort()
        val inputPort = freePort()
        val phone = StreamingPhone(scope, videoPort, inputPort)
        val app = newApp(phone.port, videoPort = videoPort, inputPort = inputPort)
        try {
            app.start()
            val first = awaitSession(app)
            // 旧代必须真正到过 STREAMING：否则"不发结束信号"可能只是启动失败豁免，
            // 代际守卫（WIN-04）就失去了区分度。
            awaitCondition("旧代到过 STREAMING") {
                first.state.value == SessionState.STREAMING
            }

            // 「应用并重连」：closeSession 先摘 _session，再建新代
            app.restart(dpiOverride = null, hwaccelEnabled = null)
            awaitCondition("新代建立") { app.session.value?.generation == 2 }

            // 等旧代协程真正收尾（状态机落到 DISCONNECTED 是收尾路径上的最后一站），
            // 再留一小段缓冲：若守卫失效，sessionEnded 会在 runSession 返回后立即被置真
            awaitCondition("旧代收尾") { first.state.value == SessionState.DISCONNECTED }
            Thread.sleep(150)

            assertFalse("被顶替的旧代不得发出结束信号（WIN-04）", first.sessionEnded.value)
            assertFalse("新代的结束信号也不该被旧代触发", app.session.value!!.sessionEnded.value)
        } finally {
            app.stop()
            phone.close()
            scope.cancel()
        }
    }

    @Test
    fun `到过 STREAMING 的会话意外断开后保留窗口并记录断开原因`() {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val videoPort = freePort()
        val inputPort = freePort()
        val phone = StreamingPhone(scope, videoPort, inputPort)
        val app = newApp(phone.port, videoPort = videoPort, inputPort = inputPort)
        try {
            app.start()
            val session = awaitSession(app)
            awaitCondition("会话到过 STREAMING") {
                session.state.value == SessionState.STREAMING
            }
            assertTrue("进入 STREAMING 后 reachedStreaming 必须为 true", session.reachedStreaming.value)

            // 手机端断开（关掉假手机 = 全部通道 EOF）→ 会话收尾。
            // 推流中意外断开不再自动关窗，保留窗口与位置，让 UI 卸载 SwingPanel 并显示恢复卡片。
            phone.close()
            awaitCondition("会话落到 DISCONNECTED") { session.state.value == SessionState.DISCONNECTED }
            Thread.sleep(150)

            assertFalse("推流中断不得触发自动关窗（sessionEnded 保持 false）", session.sessionEnded.value)
            assertSame("未被顶替时 session 应保持为当前代以展示恢复卡片", session, app.session.value)
            assertNotNull("推流中断应记录已投屏时长", session.streamingDurationSeconds.value)
            assertNotNull("推流中断应记录断开原因供恢复卡片显示", session.lastError.value)
        } finally {
            app.stop()
            scope.cancel()
        }
    }

    @Test
    fun `首帧视频画面投递后 firstFrameReceived 翻为 true`() {
        val app = newApp(freePort())
        try {
            app.start()
            val session = awaitSession(app)
            assertFalse("收到首帧前 firstFrameReceived 应为 false", session.firstFrameReceived.value)

            app.deliverDecodedFrameForTest(BufferedImage(16, 16, BufferedImage.TYPE_3BYTE_BGR))
            assertTrue("首帧投递后 firstFrameReceived 应为 true", session.firstFrameReceived.value)
        } finally {
            app.stop()
        }
    }

    @Test
    fun `黑屏与解码卡顿自动重连超过上限后发布恢复提示且支持继续观看与重连重置`() {
        val app = newApp(freePort())
        try {
            app.start()
            val gen1 = awaitSession(app)
            assertNull(app.selfHealAlert.value)

            // 第 1 次：黑屏触发自动重连（1/2）
            app.onSustainedBlackScreen(gen1.generation)
            awaitCondition("第 1 次自动重连建立第 2 代") { app.session.value?.generation == 2 }
            assertNull("未超限前不发布自愈恢复提示", app.selfHealAlert.value)

            // 过期代回调必须被代际守卫拦截
            app.onDecodeStalled(gen1.generation)
            Thread.sleep(100)
            assertEquals("过期代回调不得触发重连", 2, app.session.value?.generation)
            assertNull(app.selfHealAlert.value)

            // 第 2 次：解码卡顿触发自动重连（2/2）
            app.onDecodeStalled(2)
            awaitCondition("第 2 次自动重连建立第 3 代") { app.session.value?.generation == 3 }
            assertNull("第 2 次仍在预算内，不发布恢复提示", app.selfHealAlert.value)

            // 第 3 次：超出上限（>2），不再自动重连，而是发布 selfHealAlert
            app.onSustainedBlackScreen(3)
            val alert = app.selfHealAlert.value
            assertNotNull("超过 2 次上限必须发布自愈恢复提示", alert)
            assertEquals(DesktopApp.SelfHealReason.SUSTAINED_BLACK_SCREEN, alert!!.reason)
            assertEquals(2, alert.attemptsExhausted)
            assertEquals("超限后不得再自动重建会话代", 3, app.session.value?.generation)

            // 点击「继续观看」清空提示
            app.dismissSelfHealAlert()
            assertNull("dismissSelfHealAlert 后提示应清空", app.selfHealAlert.value)

            // 再次超限（解码卡顿路径）→ 发布 DECODE_STALLED 提示
            app.onDecodeStalled(3)
            assertEquals(DesktopApp.SelfHealReason.DECODE_STALLED, app.selfHealAlert.value?.reason)

            // 点击「重新连接」→ 重置提示并建立新会话代
            app.restart(dpiOverride = null, hwaccelEnabled = null)
            awaitCondition("手动重连建立第 4 代") { app.session.value?.generation == 4 }
            assertNull("手动重连必须清空自愈恢复提示", app.selfHealAlert.value)
        } finally {
            app.stop()
        }
    }

    @Test
    fun `openLogFile 在支持系统打开器时打开日志并在不可用时回退展示路径`() {
        val logFile = File(tmp.root, "desktop.log").apply { writeText("test log\n") }
        val openedFiles = mutableListOf<File>()
        val appWithHandler = newApp(
            controlPort = freePort(),
            logFile = logFile,
            openFileWithOs = { file ->
                openedFiles.add(file)
                true
            },
        )
        try {
            val res = appWithHandler.openLogFile()
            assertTrue("系统支持打开器时应返回 Opened", res is DesktopApp.LogOpenResult.Opened)
            assertEquals(logFile.absolutePath, res.path)
            assertEquals(listOf(logFile), openedFiles)
        } finally {
            appWithHandler.stop()
        }

        val appWithoutHandler = newApp(
            controlPort = freePort(),
            logFile = logFile,
            openFileWithOs = { false },
        )
        try {
            val res = appWithoutHandler.openLogFile()
            assertTrue("无系统打开器时应返回 Unavailable", res is DesktopApp.LogOpenResult.Unavailable)
            assertEquals(logFile.absolutePath, res.path)
        } finally {
            appWithoutHandler.stop()
        }

        val missingLog = File(tmp.root, "missing.log")
        val appMissingLog = newApp(
            controlPort = freePort(),
            logFile = missingLog,
            openFileWithOs = { true },
        )
        try {
            val res = appMissingLog.openLogFile()
            assertTrue("日志文件不存在时应返回 Unavailable 并给出路径", res is DesktopApp.LogOpenResult.Unavailable)
            assertEquals(missingLog.absolutePath, res.path)
            val reason = (res as DesktopApp.LogOpenResult.Unavailable).reason
            assertFalse("缺失日志提示不得要求编辑 config.json：$reason", reason.contains("config.json"))
            assertFalse("缺失日志提示不得暴露 log_enabled：$reason", reason.contains("log_enabled"))
        } finally {
            appMissingLog.stop()
        }
    }

    @Test
    fun `stop 返回时收尾已完成`() {
        val app = newApp(freePort())
        app.start()
        awaitSession(app)

        app.stop()

        // WIN-03 的核心断言：stop() 是同步收尾 —— 返回时当前会话必须已摘除，
        // 这样 DesktopMain 紧接着 exitProcess 才不会截断 closeSession
        assertNull("stop() 返回后 session 必须为 null", app.session.value)
    }

    @Test
    fun `restart 把新参数写进配置并按协议区间夹紧`() {
        val app = newApp(freePort())
        try {
            app.start()
            awaitSession(app)

            // 9999 越界 → 按协议区间夹到 480（WIN-08：与手机侧同一份区间定义）
            app.restart(dpiOverride = 9999, hwaccelEnabled = true)
            awaitCondition("重连完成") { app.session.value?.generation == 2 }

            assertEquals(VdDeployArgs.DPI_OVERRIDE_MAX, app.startupDpi)
            assertTrue(app.startupHwaccel)

            // 已落盘：下次启动读回同一组值
            val saved = DesktopSettingsStore(configFile).load {}
            assertEquals(VdDeployArgs.DPI_OVERRIDE_MAX, saved.startupDpi)
            assertTrue(saved.startupHwaccel)

            // null（持续黑屏自动重连用的就是这组参数）= 不改动现值
            app.restart(dpiOverride = null, hwaccelEnabled = null)
            awaitCondition("再次重连完成") { app.session.value?.generation == 3 }
            assertEquals(VdDeployArgs.DPI_OVERRIDE_MAX, app.startupDpi)
            assertTrue(app.startupHwaccel)
        } finally {
            app.stop()
        }
    }

    @Test
    fun `dev_mode 关闭时部署失败会终止会话而不是静默挂着`() {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val phone = NoShizukuPhone(scope)
        val logLines = Collections.synchronizedList(mutableListOf<String>())
        val app = newApp(phone.port, logLines)
        try {
            app.start()
            val session = awaitSession(app)

            // 握手到达假手机（"无 Shizuku"响应已回）→ 桌面端进入部署分支
            awaitCondition("假手机收到握手请求") { phone.handshakeReceived.isCompleted }

            // dev_mode 关闭 → 部署闸门拒绝 → 会话必须终止（WIN-06），而不是
            // 与 UI 一起停在"正在连接 …"看不出死活。终止的可观测信号是状态落
            // DISCONNECTED；自动关窗（sessionEnded）按启动失败豁免**不触发** ——
            // 从未到过 STREAMING 的会话不关窗，窗口留给用户改配置后重试。
            awaitCondition("会话因部署失败而终止（DISCONNECTED）") {
                session.state.value == SessionState.DISCONNECTED
            }
            assertFalse("部署失败（未到过 STREAMING）不得触发自动关窗", session.sessionEnded.value)
            assertTrue(
                "未开启 dev_mode 应记录 DeveloperModeDisabled，实际=${session.lastError.value}",
                session.lastError.value is SessionError.DeveloperModeDisabled,
            )
            assertTrue(
                "日志里应有 dev_mode 提示",
                synchronized(logLines) { logLines.any { it.contains("dev_mode") } },
            )
        } finally {
            app.stop()
            phone.close()
            scope.cancel()
        }
    }

    // ─── D-01：握手响应里的对端可控字段必须被拒绝 ───

    /**
     * 手机下发白名单外的 jar 路径 → 会话终止，且日志给出可读原因。
     *
     * 这是 CRITICAL 修复的端到端断言：`vdServerJarPath` 会原样进设备侧
     * `CLASSPATH=<path> exec app_process ...`。敌意/被占位的 LAN 主机借此在
     * 设备上以 shell 身份跑任意代码。拒绝必须**可见**（终止会话 + 日志说明），
     * 不能是静默兜底换默认路径 —— 那会让用户以为连上了。
     */
    @Test
    fun `敌意 jar 路径被拒绝并终止会话`() {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val phone = NoShizukuPhone(
            scope,
            vdServerJarPath = "/data/local/tmp/evil-vd-server.jar",
        )
        val logLines = Collections.synchronizedList(mutableListOf<String>())
        val app = newApp(
            phone.port,
            logLines,
            settings = DesktopSettings(devMode = true),
        )
        try {
            app.start()
            val session = awaitSession(app)
            awaitCondition("假手机收到握手请求") { phone.handshakeReceived.isCompleted }

            awaitCondition("会话因 jar 路径越界而终止（DISCONNECTED）") {
                session.state.value == SessionState.DISCONNECTED
            }
            assertFalse("越界路径（未到过 STREAMING）不得触发自动关窗", session.sessionEnded.value)
            assertTrue(
                "日志里应说明 jar 路径被拒: ${synchronized(logLines) { logLines.toList() }}",
                synchronized(logLines) { logLines.any { it.contains("白名单") && it.contains("vd-server.jar") } },
            )
        } finally {
            app.stop()
            phone.close()
            scope.cancel()
        }
    }

    /**
     * 对端通过 ART 冒号分隔符拼接外部 DEX/APK 路径 → 会话终止。
     */
    @Test
    fun `冒号拼接的 classpath 注入路径被拒绝并终止会话`() {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val phone = NoShizukuPhone(
            scope,
            vdServerJarPath = "/sdcard/DiLinkAuto/vd-server.jar:/data/local/tmp/canary.jar",
        )
        val logLines = Collections.synchronizedList(mutableListOf<String>())
        val app = newApp(
            phone.port,
            logLines,
            settings = DesktopSettings(devMode = true),
        )
        try {
            app.start()
            val session = awaitSession(app)
            awaitCondition("假手机收到握手请求") { phone.handshakeReceived.isCompleted }

            awaitCondition("会话因冒号 classpath 注入而终止（DISCONNECTED）") {
                session.state.value == SessionState.DISCONNECTED
            }
            assertFalse("越界路径（未到过 STREAMING）不得触发自动关窗", session.sessionEnded.value)
            assertTrue(
                "日志里应说明 jar 路径被拒: ${synchronized(logLines) { logLines.toList() }}",
                synchronized(logLines) { logLines.any { it.contains("白名单") && it.contains("vd-server.jar") } },
            )
        } finally {
            app.stop()
            phone.close()
            scope.cancel()
        }
    }

    /**
     * 手机下发非标准 adb 端口 → 会话终止。
     *
     * 端口拼进 `adb connect <host>:<port>`：对端写任意值就能让本端去连它选定的
     * 服务。必须是显式拒绝而不是"夹紧到 5555 继续"。
     */
    @Test
    fun `非标准 adb 端口被拒绝并终止会话`() {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val phone = NoShizukuPhone(scope, adbPort = 4444)
        val logLines = Collections.synchronizedList(mutableListOf<String>())
        val app = newApp(
            phone.port,
            logLines,
            settings = DesktopSettings(devMode = true),
        )
        try {
            app.start()
            val session = awaitSession(app)
            awaitCondition("假手机收到握手请求") { phone.handshakeReceived.isCompleted }

            awaitCondition("会话因端口越界而终止（DISCONNECTED）") {
                session.state.value == SessionState.DISCONNECTED
            }
            assertTrue(
                "日志里应说明端口被拒: ${synchronized(logLines) { logLines.toList() }}",
                synchronized(logLines) { logLines.any { it.contains("adb 端口非法") } },
            )
        } finally {
            app.stop()
            phone.close()
            scope.cancel()
        }
    }

    /**
     * 越界的 VD 尺寸必须被钳制而不是原样下发（D-M4 的端到端一面）。
     *
     * 敌意对端在手机上申请超大 VirtualDisplay = 设备 OOM。机器上**有** adb 时
     * `adb connect` 可能返回成功，于是部署会一路走到 launch 才失败，会话随后要等
     * 30s 的 VD-ready 超时才终止（WIN-06 的设计）——所以这里不断言"会话终止"，
     * 而是断言最终 argv:peer 给的 -1 / Int.MAX_VALUE 被钳回视口尺寸，`app_process`
     * 命令行里不出现任何越界值。
     */
    @Test
    fun `越界 VD 尺寸不会走到部署`() {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val phone = NoShizukuPhone(scope, vdWidth = -1, vdHeight = Int.MAX_VALUE)
        val logLines = Collections.synchronizedList(mutableListOf<String>())
        val app = newApp(
            phone.port,
            logLines,
            settings = DesktopSettings(devMode = true),
            adbDeployer = AdbDeployer(runner = FakeAdbRunner(), sleep = { _ -> }),
        )
        try {
            app.start()
            awaitSession(app)
            awaitCondition("假手机收到握手请求") { phone.handshakeReceived.isCompleted }

            awaitCondition("部署进入 app_process 启动阶段") {
                synchronized(logLines) { logLines.any { it.contains("app_process 参数") } }
            }
            val argsLine = synchronized(logLines) { logLines.first { it.contains("app_process 参数") } }
            // 前两个 argv = VD 宽高，走 AdbDeploy.plan 的钳制规则：
            //  - vdWidth=-1(<=0) → 回落本端视口宽(1280,偶数对齐);
            //  - vdHeight=Int.MAX_VALUE(>0) → evenMin2 + coerceIn(2,4096) → 4096
            //    (audit D-M4  sanctioned 的上限：>1080p 会让 439 车机软解崩帧).
            val args = argsLine.substringAfter("app_process 参数").trim().split(" ")
            assertEquals(1280, args[0].toInt())
            assertEquals(4096, args[1].toInt())
            // 负值与 Int.MAX_VALUE 本身都不能以任何形态出现在命令行里
            assertFalse("越界尺寸不得出现在 argv: $argsLine", argsLine.contains("MAX_VALUE"))
            assertFalse("越界尺寸不得出现在 argv: $argsLine", argsLine.contains("2147483647"))
        } finally {
            app.stop()
            phone.close()
            scope.cancel()
        }
    }

    @Test
    fun `未配置手机 IP 时启动保持空闲且 connect 会落盘并启动会话`() {
        val app = newApp(freePort(), phoneHost = "")
        try {
            app.start()
            Thread.sleep(150)

            assertNull("未配置主机时 phoneHost 应为 null", app.phoneHost)
            assertNull("未配置主机时不得启动会话", app.session.value)

            app.connect(host = "127.0.0.1", devMode = true)
            val session = awaitSession(app)
            assertEquals("127.0.0.1", app.phoneHost)
            assertTrue(app.devMode)
            assertEquals(listOf("127.0.0.1"), app.recentHosts)
            assertEquals(1, session.generation)

            val saved = DesktopSettingsStore(configFile).load {}
            assertEquals("127.0.0.1", saved.devPhoneIp)
            assertTrue(saved.devMode)
            assertEquals(listOf("127.0.0.1"), saved.recentHosts)
        } finally {
            app.stop()
        }
    }

    @Test
    fun `restart 支持同时更新手机 IP 与 dev_mode 并持久化`() {
        val app = newApp(freePort(), settings = DesktopSettings(devPhoneIp = "127.0.0.1", devMode = false))
        try {
            app.start()
            awaitSession(app)

            app.restart(
                dpiOverride = 240,
                hwaccelEnabled = true,
                phoneHost = "127.0.0.1",
                devMode = true,
            )
            awaitCondition("重连完成") { app.session.value?.generation == 2 }

            assertEquals("127.0.0.1", app.phoneHost)
            assertTrue(app.devMode)
            assertEquals(240, app.startupDpi)
            assertTrue(app.startupHwaccel)
            assertEquals(listOf("127.0.0.1"), app.recentHosts)

            val saved = DesktopSettingsStore(configFile).load {}
            assertEquals("127.0.0.1", saved.devPhoneIp)
            assertTrue(saved.devMode)
            assertEquals(240, saved.startupDpi)
            assertTrue(saved.startupHwaccel)
            assertEquals(listOf("127.0.0.1"), saved.recentHosts)
        } finally {
            app.stop()
        }
    }

    @Test
    fun `disconnect 在 STREAMING 阶段停止会话关闭 adbDeployer 并保留 phoneHost`() {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val videoPort = freePort()
        val inputPort = freePort()
        val phone = StreamingPhone(scope, videoPort, inputPort)
        val runner = CountingAdbRunner()
        val app = newApp(
            controlPort = phone.port,
            videoPort = videoPort,
            inputPort = inputPort,
            adbDeployer = AdbDeployer(runner = runner, sleep = { _ -> }),
        )
        try {
            app.start()
            val session = awaitSession(app)
            awaitCondition("会话进入 STREAMING 且输入通道就绪") {
                session.state.value == SessionState.STREAMING && session.inputConnected.value
            }

            val startNs = System.nanoTime()
            app.disconnect()
            awaitCondition("disconnect 后会话清空") { app.session.value == null }
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

            assertTrue("STREAMING 断开应在 1 秒内完成，实际=${elapsedMs}ms", elapsedMs < 1_000L)
            assertTrue("主动断开后 manuallyDisconnected 应为 true", app.manuallyDisconnected.value)
            assertEquals("主动断开必须保留 phoneHost 以便一键重连", "127.0.0.1", app.phoneHost)
            assertFalse("主动断开不得触发自动关窗", session.sessionEnded.value)
            awaitCondition("主动断开必须关闭 adbDeployer（killAll）") { runner.killAllCalls.get() > 0 }

            // 一键重连后应恢复会话并清零 manuallyDisconnected
            app.restart(dpiOverride = null, hwaccelEnabled = null)
            val reconnected = awaitSession(app)
            assertEquals(2, reconnected.generation)
            assertFalse("重连后 manuallyDisconnected 应重置为 false", app.manuallyDisconnected.value)
        } finally {
            app.stop()
            phone.close()
            scope.cancel()
        }
    }

    @Test
    fun `disconnect 在 WAITING_VD 阶段 1 秒内中止等待并保留 phoneHost`() {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val phone = WaitingVdPhone(scope)
        val runner = CountingAdbRunner()
        val app = newApp(
            controlPort = phone.port,
            adbDeployer = AdbDeployer(runner = runner, sleep = { _ -> }),
        )
        try {
            app.start()
            val session = awaitSession(app)
            awaitCondition("会话进入 WAITING_VD") { session.state.value == SessionState.WAITING_VD }

            val startNs = System.nanoTime()
            app.disconnect()
            awaitCondition("disconnect 后会话清空") { app.session.value == null }
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

            assertTrue("WAITING_VD 取消应在 1 秒内完成，实际=${elapsedMs}ms", elapsedMs < 1_000L)
            assertTrue("主动取消后 manuallyDisconnected 应为 true", app.manuallyDisconnected.value)
            assertEquals("主动取消必须保留 phoneHost", "127.0.0.1", app.phoneHost)
            assertFalse("主动取消不得触发自动关窗", session.sessionEnded.value)
            awaitCondition("主动取消必须关闭 adbDeployer") { runner.killAllCalls.get() > 0 }
        } finally {
            app.stop()
            phone.close()
            scope.cancel()
        }
    }

    @Test
    fun `离线单独修改 ADB 开关、DPI 与硬件解码立即持久化且不启动会话`() {
        val app = newApp(controlPort = freePort(), phoneHost = "")
        try {
            assertNull("初始未配置主机时不应存在会话", app.session.value)

            app.setDevMode(true)
            app.setStartupDpi(999) // 应夹紧到 480
            app.setStartupHwaccel(false)

            awaitCondition("离线设置写入 config.json") {
                val saved = DesktopSettingsStore(configFile).load {}
                saved.devMode && saved.startupDpi == 480 && !saved.startupHwaccel
            }
            assertNull("独立保存设置不得隐式启动会话", app.session.value)
            assertTrue(app.devModeFlow.value)
            assertEquals(480, app.startupDpiFlow.value)
            assertFalse(app.startupHwaccelFlow.value)
        } finally {
            app.stop()
        }
    }

    @Test
    fun `会话记录 activeDpi 与 activeHwaccel，在线修改偏好不自动重连直到手动触发`() {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val videoPort = freePort()
        val inputPort = freePort()
        val phone = StreamingPhone(scope, videoPort, inputPort)
        val app = newApp(
            controlPort = phone.port,
            videoPort = videoPort,
            inputPort = inputPort,
            settings = DesktopSettings(startupDpi = 240, startupHwaccel = true),
        )
        try {
            app.start()
            val session = awaitSession(app)
            awaitCondition("会话进入 STREAMING") { session.state.value == SessionState.STREAMING }

            assertEquals(240, session.activeDpi)
            assertTrue(session.activeHwaccel)

            app.setStartupDpi(320)
            app.setStartupHwaccel(false)
            awaitCondition("偏好流已更新") { app.startupDpiFlow.value == 320 && !app.startupHwaccelFlow.value }

            // 不自动重连：仍为第 1 代会话，且 activeDpi/activeHwaccel 反映正在运行的会话
            assertEquals(1, app.session.value?.generation)
            assertEquals(240, app.session.value?.activeDpi)
            assertTrue(app.session.value?.activeHwaccel == true)
        } finally {
            app.stop()
            phone.close()
            scope.cancel()
        }
    }

    @Test
    fun `revokePairedDevice 移除本地信任并断开当前匹配会话`() {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val videoPort = freePort()
        val inputPort = freePort()
        val phone = StreamingPhone(scope, videoPort, inputPort)
        val app = newApp(controlPort = phone.port, videoPort = videoPort, inputPort = inputPort)
        try {
            app.start()
            val session = awaitSession(app)
            awaitCondition("会话进入 STREAMING") { session.state.value == SessionState.STREAMING }

            val pairedFp = app.pairedDevicesFlow.value.firstOrNull()?.fingerprintSha256
            assertNotNull("握手完成后应有已配对手机记录", pairedFp)

            app.revokePairedDevice(pairedFp!!)
            awaitCondition("撤销配对后列表清空且活动会话断开") {
                app.pairedDevicesFlow.value.none { it.fingerprintSha256 == pairedFp } &&
                    app.session.value == null
            }
            assertTrue("撤销当前连接手机后应标记 manuallyDisconnected", app.manuallyDisconnected.value)
        } finally {
            app.stop()
            phone.close()
            scope.cancel()
        }
    }

    // ─── 辅助 ───

    private val configFile: File get() = File(tmp.root, "config.json")

    private fun newApp(
        controlPort: Int,
        logLines: MutableList<String>? = null,
        videoPort: Int = freePort(),
        inputPort: Int = freePort(),
        settings: DesktopSettings = DesktopSettings(),
        logFile: File? = null,
        openFileWithOs: (File) -> Boolean = { false },
        phoneHost: String = "127.0.0.1",
        adbDeployer: AdbDeployer = AdbDeployer(),
    ): DesktopApp {
        val collected = logLines
        val log = DesktopLog(
            file = logFile,
            fileEnabled = logFile != null,
            echoToConsole = collected != null,
            console = { line -> collected?.add(line) },
        )
        return DesktopApp(
            configFile = configFile,
            settings = settings,
            log = log,
            initialConfig = DesktopConfig(
                phoneHost = phoneHost,
                controlPort = controlPort,
                videoPort = videoPort,
                inputPort = inputPort,
                viewportWidth = 1280,
                viewportHeight = 720,
                dpiOverride = settings.startupDpi,
                connectTimeoutMs = 3_000,
            ),
            openFileWithOs = openFileWithOs,
            adbDeployer = adbDeployer,
        )
    }

    /** 拿一个"几乎必然无人监听"的端口：OS 分配后立即释放。 */
    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    private fun awaitSession(app: DesktopApp): DesktopApp.Session {
        awaitCondition("会话代建立") { app.session.value != null }
        return app.session.value!!
    }

    private fun awaitCondition(what: String, timeoutMs: Long = 8_000, cond: () -> Boolean) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (System.nanoTime() < deadline) {
            if (cond()) return
            Thread.sleep(10)
        }
        fail("等待超时：$what")
    }
}

/**
 * "VD 已就绪"的假手机：回一条 `connectionMethod=SHIZUKU` 的握手响应（跳过桌面端
 * 的 adb 部署分支），紧接着发 `VD_PORTS_BOUND`，并预先监听好视频/输入两个口。
 *
 * 桌面端状态机在收到 `VD_PORTS_BOUND` 后**立即**置 STREAMING 再连视频/输入口
 * （[DesktopConnectionService.runSession]），且视频/输入口"连上不说话"即可保持
 * 会话存活 —— 因此这条路径能让会话真正到过 STREAMING 且稳定挂住，用于驱动
 * "到过 STREAMING 的会话"的语义（2026-10-09 的关窗豁免 + WIN-04 代际守卫）。
 */
private val TEST_PHONE_TLS_IDENTITY: TlsIdentity = SelfSignedCertGenerator.generate("DesktopAppTestPhone")
    .let { (kp, cert) -> TlsIdentity(kp.private, cert) }

private fun testPhoneServerTlsConfig(): ControlTlsConfig = ControlTlsConfig(
    identity = TEST_PHONE_TLS_IDENTITY,
    peerTrustStore = InMemoryTrustedPeerStore(),
    allowTofu = true,
)

private class StreamingPhone(
    scope: CoroutineScope,
    videoPort: Int,
    inputPort: Int,
) : Closeable {

    val port: Int = ServerSocket(0).use { it.localPort }

    private val conns = CopyOnWriteArrayList<Connection>()

    /** 视频/输入口的哑监听：accept 后不通信，只让桌面端连接成功、会话保持存活。 */
    private val auxServers = listOf(videoPort, inputPort).map { p ->
        ServerSocketChannel.open().apply {
            configureBlocking(false)
            socket().reuseAddress = true
            socket().bind(InetSocketAddress(p))
        }
    }

    private val sessionAuthToken = VdSessionAuth.newAuthToken()

    private val response = HandshakeResponse(
        accepted = true,
        deviceName = "StreamingPhone",
        displayWidth = 1280,
        displayHeight = 720,
        virtualDisplayId = 7,
        adbPort = Ports.ADB_PORT,
        connectionMethod = CONNECTION_METHOD_SHIZUKU,
        vdDpi = 240,
        vdServerJarSha256 = "0123456789abcdef".repeat(4),
        sessionAuthToken = sessionAuthToken,
        lifecycleToken = VdLifecycle.encodeAuthTokenHex(VdLifecycle.generateAuthToken()),
    )

    private val job = scope.launch {
        for (aux in auxServers) {
            launch {
                while (currentCoroutineContext().isActive) {
                    val channel = try {
                        aux.accept()
                    } catch (_: ClosedChannelException) {
                        null
                    }
                    if (channel == null) {
                        delay(10)
                        continue
                    }
                    channel.configureBlocking(false)
                    VdSessionAuth.readAndVerifyServerHandshake(channel, sessionAuthToken)
                    // 挂住即可：桌面端只要求连接成功，无数据交换。
                }
            }
        }
        while (currentCoroutineContext().isActive) {
            val conn = runCatching {
                Connection.acceptTls(port, testPhoneServerTlsConfig(), scope)
            }.getOrNull() ?: break
            conns += conn
            conn.onFrames(Channel.CONTROL) { frame ->
                if (frame.messageType != ControlMsg.HANDSHAKE_REQUEST) return@onFrames
                conn.sendControl(ControlMsg.HANDSHAKE_RESPONSE, response.encode())
                conn.sendControl(ControlMsg.VD_PORTS_BOUND)
            }
            conn.start(enableHeartbeat = false)
            // 保活：控制口的 watchdog 在 10s 收不到任何帧时会主动断开（见
            // DesktopConnectionService 的心跳约定），WIN-04 用例里"旧代保持存活"
            // 靠它撑过 restart 与断言的整个窗口。
            scope.launch {
                while (currentCoroutineContext().isActive) {
                    delay(2_000)
                    runCatching { conn.sendControl(ControlMsg.HEARTBEAT_ACK) }
                }
            }
        }
    }

    init {
        Thread.sleep(60)
    }

    override fun close() {
        auxServers.forEach { runCatching { it.close() } }
        job.cancel()
        conns.forEach { runCatching { it.disconnect() } }
    }
}

/**
 * 无真实设备的假 adb 执行器：仅让 DesktopApp 部署链路走到 argv 日志，避免依赖本机设备。
 */
private class FakeAdbRunner : AdbRunner {
    override fun run(
        args: List<String>,
        waitForExit: Boolean,
        timeoutMs: Long,
        onOutput: (String) -> Unit,
    ): Boolean {
        val command = args.getOrNull(3)
        return when {
            args.firstOrNull() == "connect" -> true
            command?.contains(VdDeploy.VERIFY_OK_MARKER) == true -> true
            command == VdDeploy.PROBE_EXIT_CODE_COMMAND -> false
            else -> true
        }
    }

    override fun killAll() = Unit
}

/**
 * 无 Shizuku 的假手机：只接控制口，回一条 `connectionMethod=USB_ADB` 的接受响应，
 * **不**发 `VD_PORTS_BOUND`。驱动的正是"由本端用 adb 部署 VD"那条路径 ——
 * 部署闸门（dev_mode）拒绝后，桌面端应当立刻终止会话。
 */
private class NoShizukuPhone(
    scope: CoroutineScope,
    private val adbPort: Int = Ports.ADB_PORT,
    private val vdServerJarPath: String = VdDeploy.JAR_PATH,
    private val vdServerJarSha256: String = "0123456789abcdef".repeat(4),
    private val vdWidth: Int = 0,
    private val vdHeight: Int = 0,
    private val lifecycleToken: String = VdLifecycle.encodeAuthTokenHex(VdLifecycle.generateAuthToken()),
) : Closeable {

    val port: Int = ServerSocket(0).use { it.localPort }

    val handshakeReceived = CompletableDeferred<Unit>()
    private var acceptedConn: Connection? = null

    private val job = scope.launch {
        val conn = runCatching {
            Connection.acceptTls(port, testPhoneServerTlsConfig(), scope)
        }.getOrNull() ?: return@launch
        acceptedConn = conn
        conn.onFrames(Channel.CONTROL) { frame ->
            if (frame.messageType != ControlMsg.HANDSHAKE_REQUEST) return@onFrames
            handshakeReceived.complete(Unit)
            conn.sendControl(
                ControlMsg.HANDSHAKE_RESPONSE,
                HandshakeResponse(
                    accepted = true,
                    deviceName = "NoShizukuPhone",
                    displayWidth = 1280,
                    displayHeight = 720,
                    virtualDisplayId = 7,
                    adbPort = adbPort,
                    vdServerJarPath = vdServerJarPath,
                    vdServerJarSha256 = vdServerJarSha256,
                    connectionMethod = CONNECTION_METHOD_USB_ADB,
                    vdDpi = 240,
                    vdWidth = vdWidth,
                    vdHeight = vdHeight,
                    sessionAuthToken = VdSessionAuth.newAuthToken(),
                    lifecycleToken = lifecycleToken,
                ).encode(),
            )
        }
        conn.start(enableHeartbeat = false)
    }

    init {
        Thread.sleep(60)
    }

    override fun close() {
        job.cancel()
        runCatching { acceptedConn?.disconnect() }
    }
}

private class CountingAdbRunner : AdbRunner {
    val killAllCalls = java.util.concurrent.atomic.AtomicInteger(0)

    override fun run(
        args: List<String>,
        waitForExit: Boolean,
        timeoutMs: Long,
        onOutput: (String) -> Unit,
    ): Boolean = true

    override fun killAll() {
        killAllCalls.incrementAndGet()
    }
}

/**
 * 接受握手（SHIZUKU）但不发 VD_PORTS_BOUND 的假手机：使会话停留在 WAITING_VD，
 * 用于验证 disconnect() 在等待虚拟显示阶段能立即中止。
 */
private class WaitingVdPhone(scope: CoroutineScope) : Closeable {
    val port: Int = ServerSocket(0).use { it.localPort }
    private var acceptedConn: Connection? = null

    private val job = scope.launch {
        val conn = runCatching {
            Connection.acceptTls(port, testPhoneServerTlsConfig(), scope)
        }.getOrNull() ?: return@launch
        acceptedConn = conn
        conn.onFrames(Channel.CONTROL) { frame ->
            if (frame.messageType != ControlMsg.HANDSHAKE_REQUEST) return@onFrames
            conn.sendControl(
                ControlMsg.HANDSHAKE_RESPONSE,
                HandshakeResponse(
                    accepted = true,
                    deviceName = "WaitingVdPhone",
                    displayWidth = 1280,
                    displayHeight = 720,
                    virtualDisplayId = 7,
                    adbPort = Ports.ADB_PORT,
                    connectionMethod = CONNECTION_METHOD_SHIZUKU,
                    vdDpi = 240,
                    vdServerJarSha256 = "0123456789abcdef".repeat(4),
                    sessionAuthToken = VdSessionAuth.newAuthToken(),
                    lifecycleToken = VdLifecycle.encodeAuthTokenHex(VdLifecycle.generateAuthToken()),
                ).encode(),
            )
        }
        conn.start(enableHeartbeat = false)
    }

    init {
        Thread.sleep(60)
    }

    override fun close() {
        job.cancel()
        runCatching { acceptedConn?.disconnect() }
    }
}
