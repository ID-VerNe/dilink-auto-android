package com.dilinkauto.client.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.dilinkauto.client.AllowlistScreen
import com.dilinkauto.client.R
import com.dilinkauto.client.service.InstallStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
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
        // SettingsScreen 内有 2s 轮询 LaunchedEffect，关闭 autoAdvance 防止 waitForIdle 阻塞
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            DiLinkAutoTheme {
                CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2.0f)) {
                    Box(Modifier.size(width = 640.dp, height = 320.dp)) {
                        SettingsScreen(
                            onBack = {},
                            onOpenAllFilesAccess = {},
                            onOpenBatteryExemption = {},
                            onOpenAccessibility = {},
                            onOpenDeveloperOptions = {},
                            onOpenAllowlist = {},
                        )
                    }
                }
            }
        }
        composeRule.mainClock.advanceTimeBy(100)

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
}
