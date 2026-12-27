package com.dilinkauto.client

import android.content.Context
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import com.dilinkauto.client.ui.ShizukuNav
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class ShizukuManagerRefreshTest {

    private lateinit var context: Context
    private lateinit var originalProvider: () -> Boolean

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        originalProvider = ShizukuManager.permissionStatusProvider
        ShizukuManager.permissionStatusProvider = { false }
    }

    @After
    fun tearDown() {
        Shadows.shadowOf(context.packageManager).removePackage(ShizukuNav.SHIZUKU_PACKAGE)
        ShizukuManager.permissionStatusProvider = originalProvider
        ShizukuManager.refreshInstallStatus(context)
    }

    @Test
    fun refreshInstallStatusTracksInstallPermissionAndUninstallTransitions() {
        val shadowPm = Shadows.shadowOf(context.packageManager)
        shadowPm.removePackage(ShizukuNav.SHIZUKU_PACKAGE)

        // 1. Not installed
        assertFalse(ShizukuManager.refreshInstallStatus(context))
        assertFalse(ShizukuManager.isInstalled)
        assertFalse(ShizukuManager.isAvailable)

        // 2. Installed without permission -> needs permission
        val pkgInfo = PackageInfo().apply { packageName = ShizukuNav.SHIZUKU_PACKAGE }
        shadowPm.installPackage(pkgInfo)
        ShizukuManager.permissionStatusProvider = { false }

        assertTrue(ShizukuManager.refreshInstallStatus(context))
        assertTrue(ShizukuManager.isInstalled)
        assertFalse(ShizukuManager.isAvailable)

        // 3. Permission granted -> connected/available
        ShizukuManager.permissionStatusProvider = { true }

        assertTrue(ShizukuManager.refreshInstallStatus(context))
        assertTrue(ShizukuManager.isInstalled)
        assertTrue(ShizukuManager.isAvailable)

        // 4. Uninstalled -> resets both isInstalled and isAvailable
        shadowPm.removePackage(ShizukuNav.SHIZUKU_PACKAGE)

        assertFalse(ShizukuManager.refreshInstallStatus(context))
        assertFalse(ShizukuManager.isInstalled)
        assertFalse(ShizukuManager.isAvailable)
    }
}
