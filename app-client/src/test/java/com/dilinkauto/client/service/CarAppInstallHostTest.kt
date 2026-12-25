package com.dilinkauto.client.service

import android.content.ContextWrapper
import com.dilinkauto.client.R
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class CarAppInstallHostTest {

    @get:Rule
    val tmp: TemporaryFolder = TemporaryFolder()

    private class FakeSession
    private class FakeInstaller : CarInstaller<FakeSession> {
        var connects = 0
        override fun connect(carIp: String): FakeSession? {
            connects++
            return FakeSession()
        }
        override fun readInstalledVersion(session: FakeSession): String? = null
        override fun pushAndInstall(session: FakeSession, apkFile: File, versionLabel: String): String = "Success"
        override fun close(session: FakeSession) {}
    }

    private class FakeCtx : ContextWrapper(null)

    @Test
    fun `rejects malformed explicit IP with localized string resource without launching install`() = runTest {
        val statuses = mutableListOf<Pair<InstallStatus, String>>()
        val host = CarAppInstallHost(
            context = FakeCtx(),
            scope = this,
            connectedCarIp = { null },
            onReinstalled = {},
            onStatus = { kind, text -> statuses += kind to text },
            apkFile = tmp.newFile("app-server.apk"),
            ioDispatcher = StandardTestDispatcher(testScheduler),
            formatString = { res, args ->
                when (res) {
                    R.string.car_install_status_invalid_ip -> "无效的 IP 地址：${args.first()}"
                    else -> "res:$res"
                }
            },
        )

        host.installCarApp("invalid-ip")

        assertEquals(InstallStatus.ERROR, statuses.last().first)
        assertEquals("无效的 IP 地址：invalid-ip", statuses.last().second)
        assertFalse(host.installInFlight.get())
    }

    @Test
    fun `drops duplicate request with localized string resource when install is already in flight`() = runTest {
        val statuses = mutableListOf<Pair<InstallStatus, String>>()
        val host = CarAppInstallHost(
            context = FakeCtx(),
            scope = this,
            connectedCarIp = { null },
            onReinstalled = {},
            onStatus = { kind, text -> statuses += kind to text },
            apkFile = tmp.newFile("app-server.apk"),
            ioDispatcher = StandardTestDispatcher(testScheduler),
            formatString = { res, _ ->
                when (res) {
                    R.string.car_install_status_already_in_progress -> "安装正在进行中"
                    else -> "res:$res"
                }
            },
        )

        host.installInFlight.set(true)
        host.installCarApp("192.168.1.100")

        assertEquals(listOf(InstallStatus.INSTALLING to "安装正在进行中"), statuses)
    }

    @Test
    fun `runs install, clears prior status first, and resets in-flight flag upon completion`() = runTest {
        val statuses = mutableListOf<Pair<InstallStatus, String>>()
        val installer = FakeInstaller()
        val apk = tmp.newFile("app-server.apk")
        val coordinator = CarInstallCoordinator(
            context = FakeCtx(),
            apkFile = apk,
            installer = installer,
            connectedCarIp = { null },
            onReinstalled = {},
            status = { kind, text -> statuses += kind to text },
            resolveCarIp = { "192.168.1.100" },
            myVersionName = { "1.0.0" },
        )

        var assetsReadyCalled = false
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val host = CarAppInstallHost(
            context = FakeCtx(),
            scope = this,
            connectedCarIp = { null },
            onReinstalled = {},
            ensureAssetsReady = { assetsReadyCalled = true },
            onStatus = { kind, text -> statuses += kind to text },
            apkFile = apk,
            coordinator = coordinator,
            ioDispatcher = testDispatcher,
        )

        host.installCarApp("192.168.1.100")
        assertEquals("新安装开始时应先清空上一轮终态", InstallStatus.IDLE to "", statuses.first())

        testScheduler.advanceUntilIdle()

        assertTrue("ensureAssetsReady should have been called", assetsReadyCalled)
        assertEquals(1, installer.connects)
        assertFalse("installInFlight should be reset to false", host.installInFlight.get())
    }
}
