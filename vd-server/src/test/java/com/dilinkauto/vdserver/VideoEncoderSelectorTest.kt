package com.dilinkauto.vdserver

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import com.dilinkauto.protocol.VideoConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class VideoEncoderSelectorTest {

    private fun createDummyCodec(): MediaCodec =
        MediaCodec::class.java.getDeclaredConstructor().apply { isAccessible = true }.newInstance()

    private fun createDummySurface(): Surface =
        Surface::class.java.getDeclaredConstructor(android.graphics.SurfaceTexture::class.java)
            .apply { isAccessible = true }.newInstance(null as android.graphics.SurfaceTexture?)

    @Test
    fun probeCodecReleasesSurfaceAndCodecWhenStartFails() {
        val format = MediaFormat()
        val dummyCodec = createDummyCodec()
        val dummySurface = createDummySurface()

        val configureCalled = AtomicBoolean(false)
        val surfaceReleased = AtomicBoolean(false)
        val codecReleased = AtomicBoolean(false)

        try {
            VideoEncoderSelector.probeCodec(
                codec = dummyCodec,
                format = format,
                configure = { _, _ -> configureCalled.set(true) },
                createInputSurface = { dummySurface },
                start = { throw IllegalStateException("codec.start failed") },
                releaseCodec = { codecReleased.set(true) },
                releaseSurface = {
                    if (it === dummySurface) surfaceReleased.set(true)
                }
            )
            fail("Expected IllegalStateException")
        } catch (e: IllegalStateException) {
            assertEquals("codec.start failed", e.message)
        }

        assertTrue("configure 应被调用", configureCalled.get())
        assertTrue("start 失败时必须显式 release 输入 Surface 防止 BufferQueue 泄漏", surfaceReleased.get())
        assertTrue("start 失败时必须 release codec", codecReleased.get())
    }

    @Test
    fun probeCodecDoesNotReleaseSurfaceIfCreateInputSurfaceFails() {
        val format = MediaFormat()
        val dummyCodec = createDummyCodec()

        val surfaceReleased = AtomicBoolean(false)
        val codecReleased = AtomicBoolean(false)

        try {
            VideoEncoderSelector.probeCodec(
                codec = dummyCodec,
                format = format,
                configure = { _, _ -> },
                createInputSurface = { throw RuntimeException("createInputSurface failed") },
                start = {},
                releaseCodec = { codecReleased.set(true) },
                releaseSurface = { surfaceReleased.set(true) }
            )
            fail("Expected RuntimeException")
        } catch (e: RuntimeException) {
            assertEquals("createInputSurface failed", e.message)
        }

        assertFalse("surface 创建失败时不应调用 releaseSurface", surfaceReleased.get())
        assertTrue("创建 surface 失败时 codec 仍必须被 release", codecReleased.get())
    }

    @Test
    fun probeCodecReturnsSurfaceOnSuccessWithoutReleasing() {
        val format = MediaFormat()
        val dummyCodec = createDummyCodec()
        val dummySurface = createDummySurface()

        val surfaceReleased = AtomicBoolean(false)
        val codecReleased = AtomicBoolean(false)

        val surface = VideoEncoderSelector.probeCodec(
            codec = dummyCodec,
            format = format,
            configure = { _, _ -> },
            createInputSurface = { dummySurface },
            start = {},
            releaseCodec = { codecReleased.set(true) },
            releaseSurface = { surfaceReleased.set(true) }
        )

        assertTrue(surface === dummySurface)
        assertFalse(surfaceReleased.get())
        assertFalse(codecReleased.get())
    }

    /**
     * 源码钉子（issue #244）：`repeat-previous-frame-after` 必须直接取 VideoConfig 的
     * 微秒口径，不能在调用点再乘 1000 或写死字面量。
     *
     * JVM 单测里 `MediaFormat.setLong` 是空桩（`unitTests.isReturnDefaultValues`），
     * 写入值无法回读，只能核调用点；常量值本身由 protocol-core 的
     * `ComposeDecisionTest` 钉住。
     */
    @Test
    fun repeatPreviousFrameAfterComesFromVideoConfigMicros() {
        assertEquals(500_000L, VideoConfig.KEEP_ALIVE_COMPOSE_INTERVAL_MICROS)
        val src = sourceOf("vd-server/src/main/java/com/dilinkauto/vdserver/VideoEncoderSelector.kt")
        // 只认「调用点」那一行：新增含该 key 的注释不会让这里抛无信息的异常。
        val calls = src.lineSequence()
            .filter { "repeat-previous-frame-after" in it && "format.setLong(" in it }
            .toList()
        assertEquals(
            "VideoEncoderSelector.kt 里必须恰好有一处 `format.setLong(\"repeat-previous-frame-after\", ...)`，" +
                "实际找到 ${calls.size} 处",
            1,
            calls.size,
        )
        val line = calls.single()
        assertTrue(
            "取值必须来自 VideoConfig.KEEP_ALIVE_COMPOSE_INTERVAL_MICROS（issue #244）",
            line.contains("VideoConfig.KEEP_ALIVE_COMPOSE_INTERVAL_MICROS"),
        )
    }

    /** Gradle 测试工作目录不保证是仓库根，向上找到含源文件的目录。 */
    private fun sourceOf(relativePath: String): String {
        var dir: java.io.File? = java.io.File(".").absoluteFile
        while (dir != null) {
            val candidate = java.io.File(dir, relativePath)
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
        }
        error("找不到 $relativePath —— 测试工作目录：${java.io.File(".").absolutePath}")
    }
}
