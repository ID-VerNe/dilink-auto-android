package com.dilinkauto.client

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * [ShareActionController] 单测：验证并发防重入、Activity 生命周期校验与 ActivityNotFoundException 兜底。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class ShareActionControllerTest {

    @Test
    fun `concurrent shareCarApk and shareLogs triggers execute only once each`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val apkPrepCalls = AtomicInteger(0)
        val logPrepCalls = AtomicInteger(0)
        val launched = mutableListOf<Intent>()
        val toasts = mutableListOf<Int>()

        val controller = ShareActionController(
            scope = this,
            ioDispatcher = dispatcher,
            isHostAlive = { true },
            prepareCarApk = {
                apkPrepCalls.incrementAndGet()
                File("/tmp/car.apk")
            },
            prepareLogs = {
                logPrepCalls.incrementAndGet()
                File("/tmp/logs.zip")
            },
            uriForFile = { Uri.parse("content://test/${it.name}") },
            buildCarApkChooser = { Intent("car.chooser") },
            buildLogsChooser = { Intent("logs.chooser") },
            launchIntent = { launched.add(it) },
            showToast = { toasts.add(it) },
        )

        controller.shareCarApk()
        controller.shareCarApk()
        assertTrue(controller.isSharingCarApk.value)

        controller.shareLogs()
        controller.shareLogs()
        assertTrue(controller.isSharingLogs.value)

        advanceUntilIdle()

        assertEquals(1, apkPrepCalls.get())
        assertEquals(1, logPrepCalls.get())
        assertEquals(2, launched.size)
        assertTrue(toasts.isEmpty())
        assertFalse(controller.isSharingCarApk.value)
        assertFalse(controller.isSharingLogs.value)
    }

    @Test
    fun `catches ActivityNotFoundException and shows localized toast`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val toasts = mutableListOf<Int>()

        val controller = ShareActionController(
            scope = this,
            ioDispatcher = dispatcher,
            isHostAlive = { true },
            prepareCarApk = { File("/tmp/car.apk") },
            prepareLogs = { File("/tmp/logs.zip") },
            uriForFile = { Uri.parse("content://test/${it.name}") },
            buildCarApkChooser = { Intent("car.chooser") },
            buildLogsChooser = { Intent("logs.chooser") },
            launchIntent = { throw ActivityNotFoundException("no share target") },
            showToast = { toasts.add(it) },
        )

        controller.shareCarApk()
        advanceUntilIdle()

        assertEquals(listOf(R.string.share_no_app_available), toasts)
        assertFalse(controller.isSharingCarApk.value)
    }

    @Test
    fun `skips chooser launch when host activity becomes finishing or destroyed`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var alive = true
        val launched = mutableListOf<Intent>()
        val toasts = mutableListOf<Int>()
        val prepStarted = CompletableDeferred<Unit>()

        val controller = ShareActionController(
            scope = this,
            ioDispatcher = dispatcher,
            isHostAlive = { alive },
            prepareCarApk = { File("/tmp/car.apk") },
            prepareLogs = {
                prepStarted.complete(Unit)
                alive = false
                File("/tmp/logs.zip")
            },
            uriForFile = { Uri.parse("content://test/${it.name}") },
            buildCarApkChooser = { Intent("car.chooser") },
            buildLogsChooser = { Intent("logs.chooser") },
            launchIntent = { launched.add(it) },
            showToast = { toasts.add(it) },
        )

        controller.shareLogs()
        advanceUntilIdle()

        assertTrue(prepStarted.isCompleted)
        assertTrue("Activity 正在退出或已销毁时不得再拉起分享面板", launched.isEmpty())
        assertTrue(toasts.isEmpty())
        assertFalse(controller.isSharingLogs.value)
    }

    @Test
    fun `shows missing file toast when preparation returns null`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val toasts = mutableListOf<Int>()

        val controller = ShareActionController(
            scope = this,
            ioDispatcher = dispatcher,
            isHostAlive = { true },
            prepareCarApk = { null },
            prepareLogs = { null },
            uriForFile = { Uri.parse("content://test/${it.name}") },
            buildCarApkChooser = { Intent("car.chooser") },
            buildLogsChooser = { Intent("logs.chooser") },
            launchIntent = {},
            showToast = { toasts.add(it) },
        )

        controller.shareCarApk()
        controller.shareLogs()
        advanceUntilIdle()

        assertEquals(
            listOf(R.string.car_install_status_car_apk_not_found, R.string.share_logs_no_logs),
            toasts,
        )
        assertFalse(controller.isSharingCarApk.value)
        assertFalse(controller.isSharingLogs.value)
    }
}
