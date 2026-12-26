package com.dilinkauto.client.service

import android.content.ContextWrapper
import com.dilinkauto.client.R
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * CarInstallCoordinator 安装状态机单测。
 *
 * 依赖全部注入：CarInstaller<S> 用 fake（无需真 Dadb）、resolveCarIp 固定返回 IP、
 * myVersionName 固定返回版本号。runTest 的虚拟时钟让 finally 里的 5000ms 清屏延迟瞬间完成。
 * 由于 getString 返回 "S<id>" opaque 文本，断言以"可观测量"为准：push/connect/close 次数、
 * onReinstalled、状态回调的结构化枚举与文案、以及 statuses 末位是否被清空（keepStatus 契约）。
 *
 * C-5（issue #330）：已装版本以 `String?` 表达，`null` = 未安装；真实 `0` / `0.0` 是非空版本。
 * C-6（issue #330）：状态回调同时产出 [InstallStatus] 枚举与用户可见文案，枚举是 UI 主分类来源。
 */
class CarInstallCoordinatorTest {

    @get:Rule
    val tmp: TemporaryFolder = TemporaryFolder()

    private class FakeSession

    private class FakeInstaller : CarInstaller<FakeSession> {
        var connectResult: FakeSession? = null
        var installedVersion: String? = null
        var pushResult: String = "Success"
        var throwOnRead: Throwable? = null
        var throwOnPush: Throwable? = null

        var connects = 0
        var closes = 0
        var pushes = 0
        override fun connect(carIp: String): FakeSession? {
            connects++
            return connectResult
        }
        override fun readInstalledVersion(session: FakeSession): String? {
            throwOnRead?.let { throw it }
            return installedVersion
        }
        override fun pushAndInstall(session: FakeSession, apkFile: File, versionLabel: String): String {
            pushes++
            throwOnPush?.let { throw it }
            return pushResult
        }
        override fun close(session: FakeSession) {
            closes++
        }
    }

    private class FakeCtx : ContextWrapper(null)

    private fun coordinator(
        apk: File,
        installer: FakeInstaller,
        myVersion: String,
        statuses: MutableList<Pair<InstallStatus, String>>,
        onReinstalled: () -> Unit = {},
        resolveCarIp: suspend (String?) -> String? = { ip -> ip ?: "10.0.0.9" },
    ) = CarInstallCoordinator<FakeSession>(
        context = FakeCtx(),
        apkFile = apk,
        installer = installer,
        connectedCarIp = { null },
        onReinstalled = onReinstalled,
        status = { kind, text -> statuses += kind to text },
        resolveCarIp = resolveCarIp,
        myVersionName = { myVersion },
    )

    @Test
    fun `missing apk reports not found and retains error state`() = runTest {
        val statuses = mutableListOf<Pair<InstallStatus, String>>()
        val installer = FakeInstaller()
        val apk = File(tmp.newFolder(), "does-not-exist.apk")
        coordinator(apk, installer, "0.18.0", statuses).install("10.0.0.9")
        assertEquals(InstallStatus.ERROR, statuses.last().first)
        assertFalse("终态 ERROR 应保留，不得自动清屏", statuses.last().second.isEmpty())
        assertEquals("不应发起连接", 0, installer.connects)
    }

    @Test
    fun `connect failure keeps the auth message`() = runTest {
        val statuses = mutableListOf<Pair<InstallStatus, String>>()
        val installer = FakeInstaller().apply { connectResult = null }
        val apk = File(tmp.root, "app-server.apk").also { it.writeBytes(ByteArray(8)) }
        coordinator(apk, installer, "0.18.0", statuses).install("10.0.0.9")
        assertTrue("应尝试连接", installer.connects >= 1)
        assertEquals("无 session，不应 close", 0, installer.closes)
        assertEquals(InstallStatus.AUTH_NEEDED, statuses.last().first)
        assertFalse("keepStatus=true：末位不应被清空", statuses.last().second.isEmpty())
    }

    @Test
    fun `equal versions skip the install and retain done state`() = runTest {
        val statuses = mutableListOf<Pair<InstallStatus, String>>()
        val installer = FakeInstaller().apply {
            connectResult = FakeSession()
            installedVersion = "0.17.0"
        }
        val apk = File(tmp.root, "app-server.apk").also { it.writeBytes(ByteArray(8)) }
        coordinator(apk, installer, "0.17.0", statuses).install("10.0.0.9")
        assertEquals("已最新，不应推送", 0, installer.pushes)
        assertEquals("session 必须被关闭", 1, installer.closes)
        assertEquals("已最新路径终态应保留 DONE", InstallStatus.DONE, statuses.last().first)
        assertFalse("终态 DONE 不应自动清屏", statuses.last().second.isEmpty())
    }

    @Test
    fun `older installed version pushes and installs and retains done state`() = runTest {
        val statuses = mutableListOf<Pair<InstallStatus, String>>()
        var reinstalled = 0
        val installer = FakeInstaller().apply {
            connectResult = FakeSession()
            installedVersion = "0.17.0-dev-01"
            pushResult = "Success\n"
        }
        val apk = File(tmp.root, "app-server.apk").also { it.writeBytes(ByteArray(8)) }
        coordinator(apk, installer, "0.17.0-dev-02", statuses, onReinstalled = { reinstalled++ }).install("10.0.0.9")
        assertEquals(1, installer.pushes)
        assertEquals(1, installer.closes)
        assertEquals(1, reinstalled)
        assertEquals("安装成功路径终态应保留 DONE", InstallStatus.DONE, statuses.last().first)
        assertFalse("终态 DONE 不应自动清屏", statuses.last().second.isEmpty())
    }

    @Test
    fun `a newer installed version skips the install`() = runTest {
        val statuses = mutableListOf<Pair<InstallStatus, String>>()
        val installer = FakeInstaller().apply {
            connectResult = FakeSession()
            installedVersion = "0.18.0"
        }
        val apk = File(tmp.root, "app-server.apk").also { it.writeBytes(ByteArray(8)) }
        coordinator(apk, installer, "0.17.0", statuses).install("10.0.0.9")
        assertEquals(0, installer.pushes)
        assertEquals(1, installer.closes)
        assertTrue("更新版本仍判已最新并上报 DONE", statuses.any { it.first == InstallStatus.DONE })
    }

    @Test
    fun `a failed push surfaces the trimmed output`() = runTest {
        val statuses = mutableListOf<Pair<InstallStatus, String>>()
        val installer = FakeInstaller().apply {
            connectResult = FakeSession()
            installedVersion = "0.1.0"
            pushResult = "Failure\n[INSTALL_FAILED_ALREADY_EXISTS]\n"
        }
        val apk = File(tmp.root, "app-server.apk").also { it.writeBytes(ByteArray(8)) }
        coordinator(apk, installer, "0.18.0", statuses).install("10.0.0.9")
        assertTrue(statuses.any { it.second.contains("INSTALL_FAILED_ALREADY_EXISTS") })
        assertTrue("Failure 不该被误判为 Success", statuses.none { it.second.contains("Success") })
        assertTrue("失败路径必须上报 ERROR", statuses.any { it.first == InstallStatus.ERROR })
        assertEquals(1, installer.closes)
    }

    @Test
    fun `an exception is reported and retains the error status`() = runTest {
        val statuses = mutableListOf<Pair<InstallStatus, String>>()
        val installer = FakeInstaller().apply {
            connectResult = FakeSession()
            throwOnRead = RuntimeException("boom")
        }
        val apk = File(tmp.root, "app-server.apk").also { it.writeBytes(ByteArray(8)) }
        coordinator(apk, installer, "0.18.0", statuses).install("10.0.0.9")
        assertTrue(statuses.any { it.second.contains("boom") })
        assertEquals("异常路径终态必须保留 ERROR", InstallStatus.ERROR, statuses.last().first)
        assertTrue("异常文案必须保留", statuses.last().second.contains("boom"))
        assertEquals("异常路径也应关闭 session", 1, installer.closes)
    }

    @Test
    fun `a blank explicit ip falls back to the resolver`() = runTest {
        val statuses = mutableListOf<Pair<InstallStatus, String>>()
        val installer = FakeInstaller().apply {
            connectResult = FakeSession()
            installedVersion = "0.18.0"
        }
        val apk = File(tmp.root, "app-server.apk").also { it.writeBytes(ByteArray(8)) }
        // install("   ") → resolveCarIp 收到 "   "，我们的 resolver 返回 10.0.0.9（非空则用其值）
        coordinator(apk, installer, "0.17.0", statuses).install("   ")
        // 能走到连接说明 resolver 未因空串短路
        assertTrue(installer.connects >= 1)
    }

    // ─── C-5：未安装（null）与真实零版本必须区分 ───

    @Test
    fun `not installed null performs the first install instead of skipping`() = runTest {
        val statuses = mutableListOf<Pair<InstallStatus, String>>()
        val installer = FakeInstaller().apply {
            connectResult = FakeSession()
            installedVersion = null
            pushResult = "Success\n"
        }
        val apk = File(tmp.root, "app-server.apk").also { it.writeBytes(ByteArray(8)) }
        coordinator(apk, installer, "0.18.0", statuses).install("10.0.0.9")
        assertEquals("未安装必须走首装推送", 1, installer.pushes)
        assertTrue("首装成功路径必须上报 DONE", statuses.any { it.first == InstallStatus.DONE })
    }

    @Test
    fun `real version name zero still installs over an older embedded build`() = runTest {
        // hazard 回归：versionName=0 是真实已装版本，不是未安装哨兵；不得被判成「已最新」跳过首装。
        val statuses = mutableListOf<Pair<InstallStatus, String>>()
        val installer = FakeInstaller().apply {
            connectResult = FakeSession()
            installedVersion = "0"
            pushResult = "Success\n"
        }
        val apk = File(tmp.root, "app-server.apk").also { it.writeBytes(ByteArray(8)) }
        coordinator(apk, installer, "0.18.0", statuses).install("10.0.0.9")
        assertEquals("真实 0 版本必须推送覆盖", 1, installer.pushes)
    }

    @Test
    fun `real version name zero point zero still installs over an older embedded build`() = runTest {
        val statuses = mutableListOf<Pair<InstallStatus, String>>()
        val installer = FakeInstaller().apply {
            connectResult = FakeSession()
            installedVersion = "0.0"
            pushResult = "Success\n"
        }
        val apk = File(tmp.root, "app-server.apk").also { it.writeBytes(ByteArray(8)) }
        coordinator(apk, installer, "0.18.0", statuses).install("10.0.0.9")
        assertEquals("真实 0.0 版本必须推送覆盖", 1, installer.pushes)
    }

    // ─── C-6：结构化状态枚举随文案一起产出 ───

    @Test
    fun `reports the structured stage kind alongside the user facing text`() = runTest {
        val statuses = mutableListOf<Pair<InstallStatus, String>>()
        val installer = FakeInstaller().apply {
            connectResult = FakeSession()
            installedVersion = "0.17.0-dev-01"
            pushResult = "Success\n"
        }
        val apk = File(tmp.root, "app-server.apk").also { it.writeBytes(ByteArray(8)) }
        coordinator(apk, installer, "0.17.0-dev-02", statuses).install("10.0.0.9")

        val kinds = statuses.map { it.first }
        assertTrue("显式 IP 先走连接态", kinds.contains(InstallStatus.CONNECTING))
        assertTrue("版本校验阶段必须有 CHECKING", kinds.contains(InstallStatus.CHECKING))
        assertTrue("终态必须是 DONE", statuses.any { it.first == InstallStatus.DONE })
        // 除清屏空串外，每条可见文案都必须带非 IDLE 的结构化枚举
        statuses.filter { it.second.isNotEmpty() }.forEach { (kind, text) ->
            assertTrue("文案「$text」必须带结构化枚举", kind != InstallStatus.IDLE)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `unreachable explicit ip reports not reachable and retains error beyond 10 seconds`() = runTest {
        val statuses = mutableListOf<Pair<InstallStatus, String>>()
        val installer = FakeInstaller()
        val apk = File(tmp.root, "app-server.apk").also { it.writeBytes(ByteArray(8)) }
        coordinator(
            apk,
            installer,
            "0.18.0",
            statuses,
            resolveCarIp = { null },
        ).install("10.0.0.9")
        advanceTimeBy(15_000)
        advanceUntilIdle()
        assertEquals("不可达路径终态必须保留 ERROR", InstallStatus.ERROR, statuses.last().first)
        assertTrue(
            "显式 IP 不可达应提示 not_reachable 而非 car_not_found",
            statuses.last().second.contains(R.string.car_install_status_not_reachable.toString()) &&
                statuses.last().second.contains("10.0.0.9"),
        )
        assertEquals(0, installer.connects)
    }
}
