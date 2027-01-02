package com.dilinkauto.vdserver

import com.dilinkauto.protocol.Channel
import com.dilinkauto.protocol.ControlMsg
import com.dilinkauto.protocol.DisplayWindowMode
import com.dilinkauto.protocol.FrameCodec
import com.dilinkauto.protocol.LiveDisplayScalingMessage
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

class LiveDisplayScalingRouterTest {

    private val syncExecutor = Executor { it.run() }

    private fun sampleDisplayDump(displayId: Int, pkg: String, taskId: Int): String =
        """
        Display #$displayId (activities from top to bottom):
          * Task{abc #$taskId type=standard A=10123:$pkg}
            * ActivityRecord{def u0 $pkg/.MainActivity t$taskId}
        """.trimIndent()

    @Test
    fun `clampLiveDpi bounds values to 120 to 480`() {
        assertEquals(120, CarCommandRouter.clampLiveDpi(80))
        assertEquals(120, CarCommandRouter.clampLiveDpi(120))
        assertEquals(200, CarCommandRouter.clampLiveDpi(200))
        assertEquals(480, CarCommandRouter.clampLiveDpi(480))
        assertEquals(480, CarCommandRouter.clampLiveDpi(640))
    }

    @Test
    fun `computePortraitBounds centers 9_16 window on landscape display`() {
        // 1280x800 -> portraitWidth = 800 * 9 / 16 = 450, left = (1280 - 450) / 2 = 415, right = 865
        assertArrayEquals(
            intArrayOf(415, 0, 865, 800),
            CarCommandRouter.computePortraitBounds(1280, 800),
        )
        // Portrait display falls back to fullscreen
        assertArrayEquals(
            intArrayOf(0, 0, 720, 1280),
            CarCommandRouter.computePortraitBounds(720, 1280),
        )
    }

    @Test
    fun `dispatch SET_LIVE_DISPLAY_SCALING executes wm density and reset with 250ms debounce`() {
        val execCalls = mutableListOf<String>()
        var fakeNowNs = 1_000_000_000L
        val router = CarCommandRouter(
            exec = { execCalls += it },
            execOut = { null },
            displayId = { 7 },
            onStackEmpty = {},
            setDisplayPower = {},
            requestSyncFrame = {},
            repairLayerTree = {},
            commandExecutor = syncExecutor,
        ).apply {
            nanoTime = { fakeNowNs }
        }

        // First DPI update executes immediately
        val set200 = LiveDisplayScalingMessage(dpi = 200).encode()
        router.dispatch(FrameCodec.Frame(Channel.CONTROL, ControlMsg.SET_LIVE_DISPLAY_SCALING, set200))
        assertEquals(listOf("wm density 200 -d 7"), execCalls)

        // Rapid follow-up within 250ms is debounced
        fakeNowNs += 100_000_000L
        val set240 = LiveDisplayScalingMessage(dpi = 240).encode()
        router.dispatch(FrameCodec.Frame(Channel.CONTROL, ControlMsg.SET_LIVE_DISPLAY_SCALING, set240))
        assertEquals(1, execCalls.size)

        // After >=250ms, Auto reset executes wm density reset
        fakeNowNs += 200_000_000L
        val resetAuto = LiveDisplayScalingMessage(dpi = LiveDisplayScalingMessage.DPI_AUTO).encode()
        router.dispatch(FrameCodec.Frame(Channel.CONTROL, ControlMsg.SET_LIVE_DISPLAY_SCALING, resetAuto))
        assertEquals(listOf("wm density 200 -d 7", "wm density reset -d 7"), execCalls)
    }

    @Test
    fun `dispatch portrait and fullscreen toggle resizes task and remembers portrait package`() {
        val execOutCalls = mutableListOf<String>()
        var fakeNowNs = 1_000_000_000L
        val router = CarCommandRouter(
            exec = {},
            execOut = { cmd ->
                execOutCalls += cmd
                when {
                    cmd.startsWith("dumpsys activity activities") ->
                        sampleDisplayDump(displayId = 5, pkg = "com.tencent.mm", taskId = 42)
                    cmd.startsWith("wm size -d 5") -> "Physical size: 1280x800"
                    else -> ""
                }
            },
            displayId = { 5 },
            onStackEmpty = {},
            setDisplayPower = {},
            requestSyncFrame = {},
            repairLayerTree = {},
            commandExecutor = syncExecutor,
        ).apply {
            nanoTime = { fakeNowNs }
        }

        val toPortrait = LiveDisplayScalingMessage(
            dpi = LiveDisplayScalingMessage.DPI_UNCHANGED,
            windowMode = DisplayWindowMode.ADAPTIVE_PORTRAIT,
            packageName = "com.tencent.mm",
        ).encode()
        router.dispatch(FrameCodec.Frame(Channel.CONTROL, ControlMsg.SET_LIVE_DISPLAY_SCALING, toPortrait))
        assertTrue(router.isPortraitPackage("com.tencent.mm"))
        assertTrue(execOutCalls.any { it == "am task resize 42 415 0 865 800" })

        fakeNowNs += 300_000_000L
        val toFullscreen = LiveDisplayScalingMessage(
            dpi = LiveDisplayScalingMessage.DPI_UNCHANGED,
            windowMode = DisplayWindowMode.FULLSCREEN,
            packageName = "com.tencent.mm",
        ).encode()
        router.dispatch(FrameCodec.Frame(Channel.CONTROL, ControlMsg.SET_LIVE_DISPLAY_SCALING, toFullscreen))
        assertFalse(router.isPortraitPackage("com.tencent.mm"))
        assertTrue(execOutCalls.any { it == "am task resize 42 0 0 1280 800" })
    }

    @Test
    fun `malformed SET_LIVE_DISPLAY_SCALING payload is ignored without executing shell commands`() {
        val execCalls = mutableListOf<String>()
        val router = CarCommandRouter(
            exec = { execCalls += it },
            execOut = { null },
            displayId = { 3 },
            onStackEmpty = {},
            setDisplayPower = {},
            requestSyncFrame = {},
            repairLayerTree = {},
            commandExecutor = syncExecutor,
        )
        router.dispatch(FrameCodec.Frame(Channel.CONTROL, ControlMsg.SET_LIVE_DISPLAY_SCALING, byteArrayOf(1, 2)))
        assertTrue(execCalls.isEmpty())
    }
}
