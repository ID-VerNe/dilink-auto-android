package com.dilinkauto.server.ui.screen

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.dilinkauto.protocol.MediaMetadata
import com.dilinkauto.protocol.PlaybackState
import com.dilinkauto.server.data.PinnedAppsRepository
import com.dilinkauto.server.service.CarConnectionService
import com.dilinkauto.server.ui.theme.CarTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

/**
 * 媒体叶子宿主、4 Hz 进度条提取与 [MirrorContent] 可见性去重的 Compose UI 重组回归测试。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class MediaHostRecompositionUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun playbackStateEmissionsDoNotRecomposeMirrorSiblingOnAppScreen() {
        val service = Robolectric.buildService(CarConnectionService::class.java).get()
        val generation = service.sessionCoordinator.advanceMediaSessionGeneration()
        service.sessionCoordinator.applyMediaMetadataIfCurrent(
            generation,
            MediaMetadata("Test Track", "Test Artist", "Test Album", 180_000L),
        )
        service.sessionCoordinator.applyPlaybackStateIfCurrent(
            generation,
            PlaybackState(PlaybackState.PLAYING, positionMs = 1_000L),
        )

        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val pinnedRepo = PinnedAppsRepository(context)
        val textInputHolder = TextInputUiHolder()
        val mirrorCompositions = AtomicInteger(0)

        composeRule.setContent {
            CarTheme {
                CarContentArea(
                    service = service,
                    currentScreen = Screen.APP,
                    isConnected = true,
                    launchApp = {},
                    onHome = {},
                    pinnedApps = emptySet(),
                    onTogglePin = {},
                    pinnedRepo = pinnedRepo,
                    textInputHolder = textInputHolder,
                    modifier = Modifier.fillMaxSize(),
                    mirrorContent = { svc, _ ->
                        // 接收不稳定 service 参数，模拟生产中 MirrorContent(service, ...) 无法跳过父级重组。
                        check(svc === service)
                        mirrorCompositions.incrementAndGet()
                        Box(Modifier.fillMaxSize())
                    },
                    homeContent = { _, homeModifier ->
                        Box(homeModifier)
                    },
                )
            }
        }
        composeRule.waitForIdle()
        val baseline = mirrorCompositions.get()

        repeat(10) { idx ->
            service.sessionCoordinator.applyPlaybackStateIfCurrent(
                generation,
                PlaybackState(PlaybackState.PLAYING, positionMs = (idx + 2) * 1_000L),
            )
            composeRule.waitForIdle()
        }

        val recompositionsAfterMediaUpdates = mirrorCompositions.get() - baseline
        assertEquals(
            "10 次 playbackState 发射不应触发 MirrorContent 兄弟槽位重组",
            0,
            recompositionsAfterMediaUpdates,
        )
    }

    @Test
    fun playbackStateEmissionsDoNotRecomposeHomeSiblingOnHomeScreen() {
        val service = Robolectric.buildService(CarConnectionService::class.java).get()
        val generation = service.sessionCoordinator.advanceMediaSessionGeneration()
        service.sessionCoordinator.applyMediaMetadataIfCurrent(
            generation,
            MediaMetadata("Test Track", "Test Artist", "Test Album", 180_000L),
        )
        service.sessionCoordinator.applyPlaybackStateIfCurrent(
            generation,
            PlaybackState(PlaybackState.PLAYING, positionMs = 1_000L),
        )

        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val pinnedRepo = PinnedAppsRepository(context)
        val textInputHolder = TextInputUiHolder()
        val homeCompositions = AtomicInteger(0)

        composeRule.setContent {
            CarTheme {
                CarContentArea(
                    service = service,
                    currentScreen = Screen.HOME,
                    isConnected = true,
                    launchApp = {},
                    onHome = {},
                    pinnedApps = emptySet(),
                    onTogglePin = {},
                    pinnedRepo = pinnedRepo,
                    textInputHolder = textInputHolder,
                    modifier = Modifier.fillMaxSize(),
                    mirrorContent = { _, _ ->
                        Box(Modifier.fillMaxSize())
                    },
                    homeContent = { svc, homeModifier ->
                        // 接收不稳定 service 参数，模拟生产中 HomeContent(service, ...) 无法跳过父级重组。
                        check(svc === service)
                        homeCompositions.incrementAndGet()
                        Box(homeModifier)
                    },
                )
            }
        }
        composeRule.waitForIdle()
        val baseline = homeCompositions.get()

        repeat(10) { idx ->
            service.sessionCoordinator.applyPlaybackStateIfCurrent(
                generation,
                PlaybackState(PlaybackState.PLAYING, positionMs = (idx + 2) * 1_000L),
            )
            composeRule.waitForIdle()
        }

        val recompositionsAfterMediaUpdates = homeCompositions.get() - baseline
        assertEquals(
            "10 次 playbackState 发射不应触发 HomeContent 兄弟槽位重组",
            0,
            recompositionsAfterMediaUpdates,
        )
    }

    @Test
    fun nowPlayingBarProgressTicksRecomposeOnlyProgressRowNotHeader() {
        val headerCompositions = AtomicInteger(0)
        val progressCompositions = AtomicInteger(0)
        val probe = object : NowPlayingRecompositionProbe {
            override fun onHeaderComposed() {
                headerCompositions.incrementAndGet()
            }

            override fun onProgressComposed() {
                progressCompositions.incrementAndGet()
            }
        }

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            CarTheme {
                CompositionLocalProvider(LocalNowPlayingRecompositionProbe provides probe) {
                    NowPlayingBar(
                        metadata = MediaMetadata("Track A", "Artist A", "Album A", 120_000L),
                        playbackState = PlaybackState(PlaybackState.PLAYING, positionMs = 10_000L),
                        onPlayPause = {},
                        onNext = {},
                        onPrevious = {},
                        onSeek = {},
                        onCollapse = {},
                        showProgress = true,
                    )
                }
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()

        val initialHeader = headerCompositions.get()
        val initialProgress = progressCompositions.get()

        // 推进 1 秒（4 次 250 ms 进度刷新）
        repeat(4) {
            ShadowSystemClock.advanceBy(Duration.ofMillis(250L))
            composeRule.mainClock.advanceTimeBy(250L)
            composeRule.waitForIdle()
        }

        assertEquals(
            "4 Hz 进度跳动期间 NowPlayingBar 头部与播控按钮不应重组",
            0,
            headerCompositions.get() - initialHeader,
        )
        assertEquals(
            "1 秒播放内进度行应精确更新 4 次",
            4,
            progressCompositions.get() - initialProgress,
        )
    }

    @Test
    fun mirrorContentSkipsRedundantUpdateWhenVisibilityUnchanged() {
        val service = Robolectric.buildService(CarConnectionService::class.java).get()
        val textInputHolder = TextInputUiHolder()
        var visible by mutableStateOf(false)
        var triggerRecompose by mutableIntStateOf(0)
        val appliedVisibilityEvents = mutableListOf<Boolean>()

        composeRule.setContent {
            CarTheme {
                CompositionLocalProvider(
                    LocalMirrorUpdateProbe provides { appliedVisibilityEvents.add(it) },
                ) {
                    // 读取外部状态强制父级重组，验证 MirrorContent 在 visible 未变时不会重复执行 View 变更。
                    val ignored = triggerRecompose
                    check(ignored >= 0)
                    MirrorContent(
                        service = service,
                        textInputHolder = textInputHolder,
                        visible = visible,
                    )
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(listOf(false), appliedVisibilityEvents)

        // 触发 5 次相同 visible 的重组
        repeat(5) {
            triggerRecompose += 1
            composeRule.waitForIdle()
        }
        assertEquals(
            "visible 未变化时不应重复执行 AndroidView.update 的 View/无障碍/服务回调",
            listOf(false),
            appliedVisibilityEvents,
        )

        // 切换 visible 后应生效
        visible = true
        composeRule.waitForIdle()
        assertEquals(listOf(false, true), appliedVisibilityEvents)

        visible = false
        composeRule.waitForIdle()
        assertEquals(listOf(false, true, false), appliedVisibilityEvents)
    }
}
