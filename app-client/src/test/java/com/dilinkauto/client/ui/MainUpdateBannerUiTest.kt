package com.dilinkauto.client.ui

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.dilinkauto.client.R
import com.dilinkauto.client.service.UpdateManager
import com.dilinkauto.client.service.UpdateRetry
import com.dilinkauto.client.service.UpdateState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 主界面更新横幅错误恢复与未知来源权限引导的 Compose UI 回归测试。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class MainUpdateBannerUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val isAssertive = SemanticsMatcher.expectValue(
        SemanticsProperties.LiveRegion,
        LiveRegionMode.Assertive,
    )

    private fun res(id: Int, vararg args: Any): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id, *args)

    @After
    fun tearDown() {
        UpdateManager.setStateForTest(UpdateState.Idle)
    }

    @Test
    fun permissionRequiredBannerRendersActionsAndAssertiveLiveRegion() {
        UpdateManager.setStateForTest(
            UpdateState.PermissionRequired(
                version = "1.4.2",
                message = res(R.string.update_unknown_sources_required),
            ),
        )

        composeRule.setContent {
            DiLinkAutoTheme {
                Column {
                    MainUpdateBanner()
                }
            }
        }

        val title = res(R.string.updates_permission_title)
        val desc = res(R.string.updates_permission_desc, "1.4.2")
        composeRule.onNodeWithText(title, substring = true).assertIsDisplayed().assert(isAssertive)
        composeRule.onNodeWithText(desc, substring = true).assertIsDisplayed()
        composeRule.onNodeWithText(res(R.string.updates_open_settings_btn)).assertIsDisplayed()
        composeRule.onNodeWithText(res(R.string.updates_retry)).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(res(R.string.updates_dismiss_btn)).assertIsDisplayed()
    }

    @Test
    fun visibleErrorBannerRendersAssertiveCardAndDismissClearsRecheckError() {
        UpdateManager.setStateForTest(
            UpdateState.Error(
                message = "Download failed: timeout",
                retry = UpdateRetry.RECHECK,
                silentOnMain = false,
            ),
        )

        composeRule.setContent {
            DiLinkAutoTheme {
                Column {
                    MainUpdateBanner()
                }
            }
        }

        composeRule.onNodeWithText(res(R.string.updates_error_title), substring = true)
            .assertIsDisplayed()
            .assert(isAssertive)
        composeRule.onNodeWithText("Download failed: timeout", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText(res(R.string.updates_retry)).assertIsDisplayed()

        composeRule.onNodeWithText(res(R.string.updates_dismiss_btn)).performClick()
        assertEquals(UpdateState.Idle, UpdateManager.updateState.value)
    }

    @Test
    fun silentBackgroundCheckErrorIsHiddenOnMainBannerButVisibleInAboutSection() {
        val message = "Update check failed: offline"
        UpdateManager.setStateForTest(
            UpdateState.Error(
                message = message,
                retry = UpdateRetry.RECHECK,
                silentOnMain = true,
            ),
        )

        composeRule.setContent {
            DiLinkAutoTheme {
                Column {
                    MainUpdateBanner()
                }
            }
        }
        composeRule.onNodeWithText(message, substring = true).assertDoesNotExist()
        composeRule.onNodeWithText(res(R.string.updates_error_title), substring = true).assertDoesNotExist()
    }

    @Test
    fun silentBackgroundCheckErrorRemainsVisibleInAboutSection() {
        val message = "Update check failed: offline"
        UpdateManager.setStateForTest(
            UpdateState.Error(
                message = message,
                retry = UpdateRetry.RECHECK,
                silentOnMain = true,
            ),
        )

        composeRule.setContent {
            DiLinkAutoTheme {
                Column {
                    AboutUpdateSection()
                }
            }
        }

        composeRule.onNodeWithText(message).assertIsDisplayed().assert(isAssertive)
        composeRule.onNodeWithText(res(R.string.updates_retry)).assertIsDisplayed()
    }
}
