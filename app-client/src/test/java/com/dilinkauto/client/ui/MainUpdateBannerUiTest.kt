package com.dilinkauto.client.ui

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.assertTouchWidthIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.dilinkauto.client.R
import com.dilinkauto.client.service.UpdateManager
import com.dilinkauto.client.service.UpdateRetry
import com.dilinkauto.client.service.UpdateState
import kotlinx.coroutines.runBlocking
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

    private val isPolite = SemanticsMatcher.expectValue(
        SemanticsProperties.LiveRegion,
        LiveRegionMode.Polite,
    )

    private fun res(id: Int, vararg args: Any): String =
        ApplicationProvider.getApplicationContext<Context>().getString(id, *args)

    @After
    fun tearDown() {
        UpdateManager.clearDismissedVersion()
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
        composeRule.onNodeWithContentDescription(res(R.string.updates_dismiss_btn))
            .assertIsDisplayed()
            .assertTouchWidthIsEqualTo(48.dp)
            .assertTouchHeightIsEqualTo(48.dp)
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
        composeRule.onNodeWithContentDescription(res(R.string.updates_dismiss_btn))
            .assertIsDisplayed()
            .assertTouchWidthIsEqualTo(48.dp)
            .assertTouchHeightIsEqualTo(48.dp)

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

    @Test
    fun availableBannerDismissalPersistsForVersionAndReappearsForNewerVersion() {
        UpdateManager.init(ApplicationProvider.getApplicationContext())
        runBlocking { UpdateManager.awaitStartupRestore() }
        UpdateManager.clearDismissedVersion()
        UpdateManager.setStateForTest(
            UpdateState.Available(version = "1.4.2", sizeBytes = 4_194_304L, notes = ""),
        )

        composeRule.setContent {
            DiLinkAutoTheme {
                Column {
                    MainUpdateBanner()
                }
            }
        }

        composeRule.onNodeWithText(res(R.string.updates_available_title), substring = true)
            .assertIsDisplayed()
            .assert(isPolite)
        composeRule.onNodeWithText(res(R.string.updates_dismiss_btn)).performClick()

        assertEquals("1.4.2", UpdateManager.dismissedVersion.value)
        composeRule.onNodeWithText(res(R.string.updates_available_title), substring = true).assertDoesNotExist()

        // Newer version should reappear even though 1.4.2 was dismissed.
        UpdateManager.setStateForTest(
            UpdateState.Available(version = "1.4.3", sizeBytes = 4_194_304L, notes = ""),
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithText(res(R.string.updates_available, "1.4.3"), substring = true).assertIsDisplayed()
    }

    @Test
    fun mainUpdateBannerRendersDownloadingReadyToInstallAndInstallingStates() {
        UpdateManager.setStateForTest(UpdateState.Downloading(version = "1.4.2", progress = 37))

        composeRule.setContent {
            DiLinkAutoTheme {
                Column {
                    MainUpdateBanner()
                }
            }
        }

        composeRule.onNodeWithText(res(R.string.updates_downloading_title, "1.4.2")).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(res(R.string.updates_downloading, 25))
            .assertIsDisplayed()
            .assert(isPolite)

        UpdateManager.setStateForTest(UpdateState.ReadyToInstall(version = "1.4.2"))
        composeRule.waitForIdle()
        composeRule.onNodeWithText(res(R.string.updates_ready_title), substring = true)
            .assertIsDisplayed()
            .assert(isPolite)
        composeRule.onNodeWithText(res(R.string.updates_install_btn)).assertIsDisplayed()

        UpdateManager.setStateForTest(UpdateState.Installing(version = "1.4.2"))
        composeRule.waitForIdle()
        composeRule.onNodeWithText(res(R.string.updates_installing, "1.4.2"))
            .assertIsDisplayed()
            .assert(isPolite)
    }

    @Test
    fun aboutUpdateSectionRendersAvailableDownloadingReadyToInstallAndInstallingStates() {
        UpdateManager.setStateForTest(
            UpdateState.Available(version = "1.4.2", sizeBytes = 2_097_152L, notes = ""),
        )

        composeRule.setContent {
            DiLinkAutoTheme {
                Column {
                    AboutUpdateSection()
                }
            }
        }

        composeRule.onNodeWithText(res(R.string.updates_available, "1.4.2"), substring = true)
            .assertIsDisplayed()
            .assert(isPolite)
        composeRule.onNodeWithText(res(R.string.updates_download_btn)).assertIsDisplayed()

        UpdateManager.setStateForTest(UpdateState.Downloading(version = "1.4.2", progress = 60))
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(res(R.string.updates_downloading, 50))
            .assertIsDisplayed()
            .assert(isPolite)

        UpdateManager.setStateForTest(UpdateState.ReadyToInstall(version = "1.4.2"))
        composeRule.waitForIdle()
        composeRule.onNodeWithText(res(R.string.updates_ready, "1.4.2"))
            .assertIsDisplayed()
            .assert(isPolite)
        composeRule.onNodeWithText(res(R.string.updates_install_btn)).assertIsDisplayed()

        UpdateManager.setStateForTest(UpdateState.Installing(version = "1.4.2"))
        composeRule.waitForIdle()
        composeRule.onNodeWithText(res(R.string.updates_installing, "1.4.2"))
            .assertIsDisplayed()
            .assert(isPolite)
    }
}
