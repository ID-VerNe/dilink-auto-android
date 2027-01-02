package com.dilinkauto.client.ui

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.dilinkauto.client.AllowlistLoadingIndicator
import com.dilinkauto.client.AllowlistScreen
import com.dilinkauto.client.R
import com.dilinkauto.client.service.InstallStatus
import com.dilinkauto.client.service.PairingOutcome
import com.dilinkauto.client.service.PairingPromptState
import com.dilinkauto.protocol.PairedDevice
import com.dilinkauto.protocol.PairingChallenge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * 手机端 200% 字体缩放、窄横屏滚动与标题语义回归测试（WCAG 2.2 SC 1.3.1 / 1.4.4 / 1.4.10）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class AccessibleLayoutUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val isHeading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)

    private fun res(id: Int): String =
        ApplicationProvider.getApplicationContext<android.content.Context>().getString(id)

    @Test
    fun onboardingScreenExposesHeadingAndScrollsInLandscapeAt200PercentScale() {
        composeRule.setContent {
            DiLinkAutoTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                    Box(Modifier.size(width = 640.dp, height = 320.dp)) {
                        OnboardingScreen(
                            onComplete = {},
                            onInstallOnCar = {},
                            installStatus = "",
                        )
                    }
                }
            }
        }

        // 步骤标题具备 Heading 语义
        composeRule.onNodeWithText(res(R.string.onboarding_welcome_title)).assert(isHeading)
        // 横屏 + 200% 缩放下底部主操作按钮可滚动触达
        composeRule.onNodeWithText(res(R.string.onboarding_continue)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun mainScreenExposesTitleHeadingAt200PercentScale() {
        composeRule.setContent {
            DiLinkAutoTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                    Box(Modifier.size(width = 640.dp, height = 320.dp)) {
                        MainScreen(
                            onStartService = {},
                            onStopService = {},
                            onInstallOnCar = {},
                            onOpenSettings = {},
                            onShareLogs = {},
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithText(res(R.string.main_title)).assert(isHeading).assertIsDisplayed()
    }

    @Test
    fun allowlistScreenExposesTitleHeadingAt200PercentScale() {
        composeRule.setContent {
            DiLinkAutoTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                    Box(Modifier.size(width = 640.dp, height = 320.dp)) {
                        AllowlistScreen(onBack = {})
                    }
                }
            }
        }

        composeRule.onNodeWithText(res(R.string.allowlist_title)).assert(isHeading).assertIsDisplayed()
    }

    @Test
    fun settingsScreenExposesScreenTitleAndAllFourSectionHeadings() {
        composeRule.setContent {
            DiLinkAutoTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                    Box(Modifier.size(width = 640.dp, height = 320.dp)) {
                        SettingsScreen(
                            onBack = {},
                            onOpenBatteryExemption = {},
                            onOpenDeveloperOptions = {},
                            onOpenAllowlist = {},
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithText(res(R.string.settings_title)).assert(isHeading)
        listOf(
            R.string.settings_permissions,
            R.string.settings_service,
            R.string.settings_debug,
            R.string.about_title,
        ).forEach { id ->
            composeRule.onNodeWithText(res(id)).assert(isHeading)
        }
    }

    @Test
    fun adaptiveActionButtonExpandsVerticallyWhenTextWrapsAt200PercentScale() {
        val longLabel = "启动并部署车机投屏服务到已连接的比亚迪车机屏幕"
        composeRule.setContent {
            DiLinkAutoTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                    Box(Modifier.size(width = 240.dp, height = 240.dp)) {
                        AdaptiveActionButton(
                            onClick = {},
                            modifier = Modifier.fillMaxWidth(),
                            minHeight = 48.dp,
                        ) {
                            Text(longLabel)
                        }
                    }
                }
            }
        }

        val bounds = composeRule.onNodeWithText(longLabel).getBoundsInRoot()
        val textHeight = bounds.bottom - bounds.top
        assertTrue("200% 缩放换行后按钮文本高度应突破 48dp 下限，实际=$textHeight", textHeight > 48.dp)
    }

    @Test
    fun carSetupInstallSectionRendersErrorAndDismissWithoutInlineRetryAt200PercentScale() {
        val errorMessage = "安装失败"
        composeRule.setContent {
            DiLinkAutoTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                    Box(Modifier.size(width = 360.dp, height = 320.dp)) {
                        AdaptiveScrollColumn {
                            CarSetupInstallSection(
                                installStatus = errorMessage,
                                installStatusKind = InstallStatus.ERROR,
                            )
                        }
                    }
                }
            }
        }

        composeRule.onNodeWithText(errorMessage).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(res(R.string.updates_dismiss_btn)).performScrollTo().assertIsDisplayed()
        composeRule.onAllNodesWithText(res(R.string.car_app_retry)).assertCountEquals(0)
    }

    @Test
    fun onboardingCarSetupErrorRendersSingleWorkingRetryInBottomBarAt200PercentScale() {
        var retryClicks = 0
        val errorMessage = "安装失败"
        composeRule.setContent {
            DiLinkAutoTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                    Box(Modifier.size(width = 360.dp, height = 640.dp)) {
                        OnboardingScreen(
                            onComplete = {},
                            onInstallOnCar = { retryClicks++ },
                            installStatus = errorMessage,
                            installStatusKind = InstallStatus.ERROR,
                        )
                    }
                }
            }
        }

        val carSetupTitle = res(R.string.onboarding_car_setup_title)
        val continueLabel = res(R.string.onboarding_continue)
        val skipLabel = res(R.string.onboarding_skip_btn)
        repeat(6) {
            if (composeRule.onAllNodesWithText(carSetupTitle).fetchSemanticsNodes().isNotEmpty()) {
                return@repeat
            }
            if (composeRule.onAllNodesWithText(skipLabel).fetchSemanticsNodes().isNotEmpty()) {
                composeRule.onNodeWithText(skipLabel).performScrollTo().performClick()
            } else if (composeRule.onAllNodesWithText(continueLabel).fetchSemanticsNodes().isNotEmpty()) {
                composeRule.onNodeWithText(continueLabel).performScrollTo().performClick()
            }
            composeRule.waitForIdle()
        }

        composeRule.onNodeWithText(carSetupTitle).assertIsDisplayed()
        // 仅底栏渲染一个可用的重试按钮，不再出现内联重复按钮
        val retryLabel = res(R.string.car_app_retry)
        composeRule.onAllNodesWithText(retryLabel).assertCountEquals(1)
        composeRule.onNodeWithText(retryLabel).performScrollTo().assertIsDisplayed().performClick()
        assertEquals(1, retryClicks)
        // 底栏跳过按钮在 200% 字体缩放下依然可滚动触达
        composeRule.onNodeWithText(skipLabel).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun allowlistScreenWrapsLongNamesAndScrollsInLandscapeAt200PercentScale() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val shadowPm = Shadows.shadowOf(context.packageManager)
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)

        val longLabel = "Ultra Long Automotive Navigation And Media Companion Application Name"
        val longPkg = "com.example.automotive.navigation.companion.very.long.package.identifier"
        val tailLabel = "Zeta Tail App"
        val tailPkg = "com.example.zeta.tail"

        val fakeApps = listOf(
            longPkg to longLabel,
            "com.example.beta.app" to "Beta App",
            "com.example.gamma.app" to "Gamma App",
            "com.example.delta.app" to "Delta App",
            tailPkg to tailLabel,
        )
        fakeApps.forEach { (pkg, label) ->
            shadowPm.addResolveInfoForIntent(launcherIntent, launcherResolveInfo(pkg, label))
        }

        composeRule.setContent {
            DiLinkAutoTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                    Box(Modifier.size(width = 640.dp, height = 320.dp)) {
                        AllowlistScreen(onBack = {})
                    }
                }
            }
        }

        // 等待异步加载完成后，滚动到长名称应用行并验证可换行且不裁切
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodes(hasText(res(R.string.allowlist_select_all))).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(longLabel))
        composeRule.onNodeWithText(longLabel).assertIsDisplayed()
        composeRule.onNodeWithText(longPkg).assertIsDisplayed()

        val rowBounds = composeRule.onNodeWithText(longLabel).getBoundsInRoot()
        val rowHeight = rowBounds.bottom - rowBounds.top
        assertTrue("200% 缩放下长应用名与包名应多行折行而非单行裁切，实际高度=$rowHeight", rowHeight > 80.dp)

        // 继续滚动至列表尾部应用，验证列表可顺畅滚动触达
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(tailLabel))
        composeRule.onNodeWithText(tailLabel).assertIsDisplayed()
    }

    @Test
    fun onboardingTopBarExposesLocalizedStepProgress() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val expected = context.getString(R.string.onboarding_step_progress, 3, 6)

        composeRule.setContent {
            DiLinkAutoTheme {
                OnboardingTopBar(
                    stepCount = 6,
                    currentStep = 2,
                    showBack = true,
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithContentDescription(expected).assertIsDisplayed()
    }

    @Test
    fun installStageProgressExposesDoneActiveAndPendingStateDescriptions() {
        composeRule.setContent {
            DiLinkAutoTheme {
                InstallStageProgress(
                    status = res(R.string.car_install_status_pushing),
                    statusKind = InstallStatus.PUSHING,
                )
            }
        }

        val hasDoneState = SemanticsMatcher.expectValue(
            SemanticsProperties.StateDescription,
            res(R.string.install_stage_done),
        )
        val hasActiveState = SemanticsMatcher.expectValue(
            SemanticsProperties.StateDescription,
            res(R.string.install_stage_active),
        )
        val hasPendingState = SemanticsMatcher.expectValue(
            SemanticsProperties.StateDescription,
            res(R.string.install_stage_pending),
        )

        composeRule.onNodeWithText(res(R.string.car_install_status_searching)).assert(hasDoneState)
        composeRule.onNodeWithText(res(R.string.car_install_status_connecting)).assert(hasDoneState)
        composeRule.onNodeWithText(res(R.string.car_install_status_checking_version)).assert(hasDoneState)
        composeRule.onNode(
            hasText(res(R.string.car_install_status_pushing)) and hasActiveState,
        ).assertIsDisplayed()
        composeRule.onNodeWithText(res(R.string.car_install_status_installing_stage)).assert(hasPendingState)
        composeRule.onNodeWithText(res(R.string.car_install_status_launching)).assert(hasPendingState)
    }

    @Test
    fun allowlistLoadingIndicatorExposesContentDescriptionAndPoliteLiveRegion() {
        composeRule.setContent {
            DiLinkAutoTheme {
                AllowlistLoadingIndicator()
            }
        }

        val isPolite = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        composeRule.onNodeWithContentDescription(res(R.string.allowlist_loading))
            .assertIsDisplayed()
            .assert(isPolite)
    }

    @Test
    fun manualIpDisclosureButtonsExposeExpandedAndCollapsedState() {
        val collapsedMatcher = SemanticsMatcher.expectValue(
            SemanticsProperties.StateDescription,
            res(R.string.disclosure_collapsed),
        )
        val expandedMatcher = SemanticsMatcher.expectValue(
            SemanticsProperties.StateDescription,
            res(R.string.disclosure_expanded),
        )

        composeRule.setContent {
            DiLinkAutoTheme {
                var expanded by remember { mutableStateOf(false) }
                AdaptiveScrollColumn {
                    CarSetupInstallSection(
                        installStatus = "",
                        installStatusKind = InstallStatus.IDLE,
                        showManualIp = expanded,
                        onToggleManualIp = { expanded = !expanded },
                    )
                }
            }
        }

        val button = composeRule.onNodeWithText(res(R.string.manual_ip))
        button.assert(collapsedMatcher)
        button.performClick()
        button.assert(expandedMatcher)
    }

    @Test
    fun mainScreenManualIpDisclosureButtonExposesExpandedAndCollapsedState() {
        val collapsedMatcher = SemanticsMatcher.expectValue(
            SemanticsProperties.StateDescription,
            res(R.string.disclosure_collapsed),
        )
        val expandedMatcher = SemanticsMatcher.expectValue(
            SemanticsProperties.StateDescription,
            res(R.string.disclosure_expanded),
        )

        composeRule.setContent {
            DiLinkAutoTheme {
                MainScreen(
                    onStartService = {},
                    onStopService = {},
                    onInstallOnCar = {},
                    onOpenSettings = {},
                    onShareLogs = {},
                )
            }
        }

        val button = composeRule.onNodeWithText(res(R.string.manual_ip))
        button.performScrollTo().assert(collapsedMatcher)
        button.performClick()
        button.assert(expandedMatcher)
    }

    @Test
    fun manualCarIpFieldAttachesAssertiveLiveRegionOnlyOnError() {
        val errorMessage = "Invalid IP address: 999.1.1.1"
        val isAssertive = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive)
        val hasNoLiveRegion = SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion)

        var errorState by mutableStateOf<String?>(null)
        composeRule.setContent {
            DiLinkAutoTheme {
                ManualCarIpField(
                    value = "999.1.1.1",
                    onValueChange = {},
                    errorText = errorState,
                )
            }
        }

        composeRule.onNodeWithText(res(R.string.car_install_ip_hint)).assert(hasNoLiveRegion)

        errorState = errorMessage
        composeRule.onNodeWithText(errorMessage).assertIsDisplayed().assert(isAssertive)
    }

    @Test
    fun carInstallCardShareButtonInvokesCallback() {
        var shareClicks = 0
        composeRule.setContent {
            DiLinkAutoTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                    Box(Modifier.size(width = 360.dp, height = 320.dp)) {
                        AdaptiveScrollColumn {
                            CarInstallCard(
                                installStatus = "",
                                installStatusKind = InstallStatus.IDLE,
                                onInstallOnCar = {},
                                onShareCarApk = { shareClicks++ },
                            )
                        }
                    }
                }
            }
        }

        composeRule.onNodeWithText(res(R.string.share_car_apk)).performScrollTo().performClick()
        assertEquals(1, shareClicks)
    }

    @Test
    fun carSetupInstallSectionShareButtonInvokesCallback() {
        var shareClicks = 0
        composeRule.setContent {
            DiLinkAutoTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                    Box(Modifier.size(width = 360.dp, height = 320.dp)) {
                        AdaptiveScrollColumn {
                            CarSetupInstallSection(
                                installStatus = "",
                                installStatusKind = InstallStatus.IDLE,
                                onShareCarApk = { shareClicks++ },
                            )
                        }
                    }
                }
            }
        }

        composeRule.onNodeWithText(res(R.string.share_car_apk)).performScrollTo().performClick()
        assertEquals(1, shareClicks)
    }

    @Test
    fun pairingConfirmationDialogScrollsAt200PercentScaleAndSpeaksDigitsWithoutPerSecondLiveRegion() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val nowMs = android.os.SystemClock.elapsedRealtime()
        val prompt = PairingPromptState(
            challenge = PairingChallenge(
                deviceName = "BYD Han",
                sasCode = "482915",
                peerFingerprintSha256 = "0123456789abcdef".repeat(4),
            ),
            deadlineElapsedMs = nowMs + 45_000L,
            timeoutMs = 60_000L,
            outcome = PairingOutcome.PENDING,
        )
        var approved = 0

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            DiLinkAutoTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                    Box(Modifier.size(width = 640.dp, height = 320.dp)) {
                        PairingConfirmationDialog(
                            state = prompt,
                            onApprove = { approved++ },
                            onDecline = {},
                            onDismissExpired = {},
                        )
                    }
                }
            }
        }
        composeRule.mainClock.advanceTimeByFrame()

        val expectedSasCd = context.getString(R.string.pairing_sas_code_cd, formatSasForSpeech("482915"))
        composeRule.onNodeWithContentDescription(expectedSasCd).performScrollTo().assertIsDisplayed()

        // 倒计时文本不得附加 liveRegion，避免每秒打断 TalkBack
        val remainingText = context.getString(R.string.pairing_countdown_remaining, 45)
        composeRule.onNodeWithText(remainingText)
            .performScrollTo()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
            .assertIsDisplayed()

        composeRule.onNodeWithText(res(R.string.pairing_approve_btn)).performClick()
        assertEquals(1, approved)
    }

    @Test
    fun pairingConfirmationDialogExpiredStateAnnouncesPolitelyAndDismisses() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val prompt = PairingPromptState(
            challenge = PairingChallenge(
                deviceName = "BYD Seal",
                sasCode = "123456",
                peerFingerprintSha256 = "abcdef0123456789".repeat(4),
            ),
            deadlineElapsedMs = 0L,
            timeoutMs = 60_000L,
            outcome = PairingOutcome.EXPIRED,
        )
        var dismissed = 0

        composeRule.setContent {
            DiLinkAutoTheme {
                PairingConfirmationDialog(
                    state = prompt,
                    onApprove = {},
                    onDecline = {},
                    onDismissExpired = { dismissed++ },
                )
            }
        }

        val expiredMsg = context.getString(R.string.pairing_expired_message, "BYD Seal")
        composeRule.onNodeWithText(expiredMsg)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertIsDisplayed()
        composeRule.onNodeWithText(res(R.string.action_dismiss)).performClick()
        assertEquals(1, dismissed)
    }

    @Test
    fun pairedDeviceRowAndRevokeDialogExposeDeviceScopedCdAndActiveWarning() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val device = PairedDevice(
            fingerprintSha256 = "0123456789abcdef".repeat(4),
            deviceName = "BYD Han",
            pairedAtMs = 1_000L,
        )
        var revokeRequested = 0
        var confirmed = 0
        var cancelled = 0

        composeRule.setContent {
            DiLinkAutoTheme {
                var showConfirm by remember { mutableStateOf(false) }
                PairedDeviceRow(
                    device = device,
                    onRevoke = {
                        revokeRequested++
                        showConfirm = true
                    },
                )
                if (showConfirm) {
                    RevokePairedDeviceDialog(
                        device = device,
                        isActivelyConnected = true,
                        onConfirm = {
                            confirmed++
                            showConfirm = false
                        },
                        onDismiss = {
                            cancelled++
                            showConfirm = false
                        },
                    )
                }
            }
        }

        val expectedRevokeCd = context.getString(R.string.paired_device_revoke_cd, "BYD Han")
        composeRule.onNodeWithContentDescription(expectedRevokeCd).assertIsDisplayed().performClick()
        assertEquals(1, revokeRequested)

        // 活跃连接警告可见，取消不触发确认
        composeRule.onNodeWithText(res(R.string.paired_device_revoke_active_warning)).assertIsDisplayed()
        composeRule.onNodeWithText(res(R.string.action_cancel)).performClick()
        assertEquals(1, cancelled)
        assertEquals(0, confirmed)

        // 再次打开并确认撤销
        composeRule.onNodeWithContentDescription(expectedRevokeCd).performClick()
        composeRule.onNodeWithText(res(R.string.paired_device_revoke_confirm_title)).assertIsDisplayed()
        composeRule.onAllNodesWithText(res(R.string.paired_device_revoke)).let { nodes ->
            nodes[nodes.fetchSemanticsNodes().lastIndex].performClick()
        }
        assertEquals(1, confirmed)
    }

    @Test
    fun settingsIdleTimeoutDialogScrollsInLandscapeAt200PercentScale() {
        composeRule.setContent {
            DiLinkAutoTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                    Box(Modifier.size(width = 640.dp, height = 320.dp)) {
                        SettingsScreen(
                            onBack = {},
                            onOpenBatteryExemption = {},
                            onOpenDeveloperOptions = {},
                            onOpenAllowlist = {},
                        )
                    }
                }
            }
        }

        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        composeRule.onNodeWithText(res(R.string.idle_timeout_title)).performScrollTo().performClick()
        // 最后一个选项在 640x320 横屏 + 200% 字体缩放下可滚动触达
        composeRule.onNodeWithText(context.getString(R.string.idle_timeout_minutes, 15))
            .performScrollTo()
            .assertIsDisplayed()
    }

    private fun launcherResolveInfo(pkg: String, label: String): ResolveInfo =
        ResolveInfo().apply {
            nonLocalizedLabel = label
            activityInfo = ActivityInfo().apply {
                packageName = pkg
                name = "$pkg.MainActivity"
                applicationInfo = ApplicationInfo().apply {
                    packageName = pkg
                    nonLocalizedLabel = label
                }
            }
        }
}
