package com.dilinkauto.server.ui.screen

import com.dilinkauto.protocol.MediaMetadata
import com.dilinkauto.protocol.PlaybackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NowPlayingUiStateTest {

    @Test
    fun `formatMediaSubtitle joins only when both artist and album are non-blank`() {
        assertEquals("Artist — Album", formatMediaSubtitle("Artist", "Album"))
        assertEquals("Artist — Album", formatMediaSubtitle("  Artist  ", "  Album  "))
        assertEquals("Artist", formatMediaSubtitle("Artist", ""))
        assertEquals("Artist", formatMediaSubtitle("Artist", "   "))
        assertEquals("Album", formatMediaSubtitle("", "Album"))
        assertEquals("Album", formatMediaSubtitle("   ", "Album"))
        assertNull(formatMediaSubtitle("", ""))
        assertNull(formatMediaSubtitle("   ", "\t\n"))
    }

    @Test
    fun `formatMediaTime formats minutes and hours cleanly`() {
        assertEquals("0:00", formatMediaTime(-500L))
        assertEquals("0:00", formatMediaTime(0L))
        assertEquals("0:05", formatMediaTime(5_000L))
        assertEquals("1:05", formatMediaTime(65_000L))
        assertEquals("3:30", formatMediaTime(210_000L))
        assertEquals("1:01:01", formatMediaTime(3_661_000L))
    }

    @Test
    fun `interpolatePlaybackPositionMs advances only while playing and clamps to duration`() {
        val playing = PlaybackState(PlaybackState.PLAYING, positionMs = 10_000L)
        assertEquals(12_500L, interpolatePlaybackPositionMs(playing, elapsedSinceUpdateMs = 2_500L, durationMs = 60_000L))
        assertEquals(60_000L, interpolatePlaybackPositionMs(playing, elapsedSinceUpdateMs = 99_000L, durationMs = 60_000L))

        val paused = PlaybackState(PlaybackState.PAUSED, positionMs = 10_000L)
        assertEquals(10_000L, interpolatePlaybackPositionMs(paused, elapsedSinceUpdateMs = 5_000L, durationMs = 60_000L))

        val stopped = PlaybackState(PlaybackState.STOPPED, positionMs = 0L)
        assertEquals(0L, interpolatePlaybackPositionMs(stopped, elapsedSinceUpdateMs = 5_000L, durationMs = 60_000L))

        assertEquals(0L, interpolatePlaybackPositionMs(null, elapsedSinceUpdateMs = 5_000L, durationMs = 60_000L))
    }

    @Test
    fun `shouldShowNowPlaying requires both active connection and metadata`() {
        val metadata = MediaMetadata("Title", "Artist", "Album", 180_000L)
        assertTrue(shouldShowNowPlaying(connected = true, metadata = metadata))
        assertFalse(shouldShowNowPlaying(connected = false, metadata = metadata))
        assertFalse(shouldShowNowPlaying(connected = true, metadata = null))
        assertFalse(shouldShowNowPlaying(connected = false, metadata = null))
    }

    @Test
    fun `mini player mode transitions follow collapsed, compact, expanded contract`() {
        assertEquals(MiniPlayerMode.COLLAPSED, collapseMiniPlayer())
        assertEquals(MiniPlayerMode.EXPANDED, expandMiniPlayer())
        assertEquals(MiniPlayerMode.COMPACT, restoreMiniPlayer())
    }

    @Test
    fun `HomeScreen no longer renders duplicate NowPlayingBar and CarShell owns overlay`() {
        val homeSrc = readRepoFile("app-server/src/main/java/com/dilinkauto/server/ui/screen/HomeScreen.kt")
        val shellSrc = readRepoFile("app-server/src/main/java/com/dilinkauto/server/ui/screen/CarShell.kt")

        assertFalse("HomeContent must not render duplicate NowPlayingBar", homeSrc.contains("NowPlayingBar("))
        assertTrue("CarShell must render docked NowPlayingBar", shellSrc.contains("NowPlayingBar("))
        assertTrue("CarShell must render collapsible NowPlayingOverlay", shellSrc.contains("NowPlayingOverlay("))
    }

    private fun readRepoFile(relativePath: String): String {
        val candidates = listOf(File(relativePath), File("..", relativePath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
        return file.readText()
    }
}
