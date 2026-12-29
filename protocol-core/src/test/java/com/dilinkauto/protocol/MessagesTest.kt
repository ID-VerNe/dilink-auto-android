package com.dilinkauto.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MessagesTest {

    @Test
    fun testHandshakeRequestRoundTrip() {
        val original = HandshakeRequest(
            protocolVersion = PROTOCOL_VERSION,
            deviceName = "TestPhone",
            screenWidth = 1080,
            screenHeight = 2400,
            supportedFeatures = 0x07,
            displayMode = DISPLAY_MODE_VIRTUAL,
            screenDpi = 440,
            appVersionCode = 100,
            targetFps = 60,
            appVersionName = "1.0.0",
            dpiOverride = 213,
            bitrate = 3_000_000,
            vdAreaTier = VdAreaTier.COMPAT_2560,
        )
        val encoded = original.encode()
        val decoded = HandshakeRequest.decode(encoded)

        assertEquals(original.protocolVersion, decoded.protocolVersion)
        assertEquals(original.deviceName, decoded.deviceName)
        assertEquals(original.screenWidth, decoded.screenWidth)
        assertEquals(original.screenHeight, decoded.screenHeight)
        assertEquals(original.supportedFeatures, decoded.supportedFeatures)
        assertEquals(original.displayMode, decoded.displayMode)
        assertEquals(original.screenDpi, decoded.screenDpi)
        assertEquals(original.appVersionCode, decoded.appVersionCode)
        assertEquals(original.targetFps, decoded.targetFps)
        assertEquals(original.appVersionName, decoded.appVersionName)
        assertEquals(original.dpiOverride, decoded.dpiOverride)
        assertEquals(original.bitrate, decoded.bitrate)
        assertEquals(original.vdAreaTier, decoded.vdAreaTier)
    }

    @Test
    fun testHandshakeRequest_AreaTierTailIsBackwardCompatible() {
        // 新 peer 编码带 vdAreaTier 的尾字段：它必须紧贴在后加的时钟字段之前。
        // 若 encode() 漏写该字段，这里会先红，而不是靠「砍掉刚编码的尾字节」蒙混过去。
        // issue #276：clock 两个 int64（各 8B）追加在 vdAreaTier 之后，故档位距尾部 20B。
        val full = HandshakeRequest(
            deviceName = "TestPhone",
            screenWidth = 1080,
            screenHeight = 2400,
            screenDpi = 440,
            appVersionCode = 100,
            dpiOverride = 213,
            bitrate = 3_000_000,
            vdAreaTier = VdAreaTier.COMPAT_2560,
        ).encode()
        assertEquals(VdAreaTier.COMPAT_2560, HandshakeRequest.decode(full).vdAreaTier)
        assertEquals(
            VdAreaTier.COMPAT_2560,
            ByteBuffer.wrap(full, full.size - 4 - 8 - 8, 4).order(ByteOrder.BIG_ENDIAN).int,
        )
    }

    @Test
    fun testHandshakeRequest_DpiOverrideOmittedByOldPeer_DecodesAsZero() {
        // An older car that doesn't send the trailing dpiOverride field must
        // decode as 0 (auto), keeping the wire format backward-compatible.
        // Layout: ver(4) nameLen(2) name(4) sw(4) sh(4) feat(4) mode(1) dpi(4) verCode(4) fps(4) verNameLen(2)
        val buf = ByteBuffer.allocate(4 + 2 + 4 + 4 + 4 + 4 + 1 + 4 + 4 + 4 + 2).order(ByteOrder.BIG_ENDIAN)
        buf.putInt(PROTOCOL_VERSION)
        buf.putShort(4) // nameLen
        buf.put("Test".toByteArray(Charsets.UTF_8))
        buf.putInt(1080) // screenWidth
        buf.putInt(1920) // screenHeight
        buf.putInt(7) // supportedFeatures
        buf.put(1.toByte()) // displayMode
        buf.putInt(160) // screenDpi
        buf.putInt(100) // appVersionCode
        buf.putInt(60) // targetFps
        buf.putShort(0) // verNameLen
        // No trailing dpiOverride — simulates an old peer.

        val decoded = HandshakeRequest.decode(buf.array())
        assertEquals(0, decoded.dpiOverride)
        assertEquals(0, decoded.bitrate)
        // 缺 vdAreaTier 尾字段也必须回落默认档，而不是误用兼容档把面积放回去。
        assertEquals(VdAreaTier.AUTO, decoded.vdAreaTier)
    }

    @Test
    fun testHandshakeRequestUnsignedLengthPreventsNegativeArraySize() {
        // Construct a buffer where nameLen has the sign bit set (e.g. 0x8004.toShort())
        // Without `and 0xFFFF`, this would be -32764 and throw NegativeArraySizeException
        val len = 0x8004.toShort()
        val buf = ByteBuffer.allocate(100).order(ByteOrder.BIG_ENDIAN)
        buf.putInt(PROTOCOL_VERSION)
        buf.putShort(len)
        val data = buf.array()

        try {
            HandshakeRequest.decode(data)
            fail("Expected ProtocolDecodeException due to truncated buffer")
        } catch (e: NegativeArraySizeException) {
            fail("NegativeArraySizeException thrown: signed short was not masked to unsigned!")
        } catch (e: ProtocolDecodeException) {
            // Expected: parsed len as positive 32772, declared length exceeds remaining buffer
        }
    }

    @Test
    fun testHandshakeResponseRoundTrip() {
        val original = HandshakeResponse(
            protocolVersion = PROTOCOL_VERSION,
            accepted = true,
            deviceName = "CarUnit",
            displayWidth = 1920,
            displayHeight = 1080,
            virtualDisplayId = 42,
            adbPort = 5555,
            vdServerJarPath = "/data/local/tmp/vd-server.jar",
            connectionMethod = CONNECTION_METHOD_USB_ADB,
            vdDpi = 160,
            vdWidth = 3192,
            vdHeight = 1794,
            supportedFeatures = FEATURE_VIDEO or FEATURE_AUDIO,
        )
        val encoded = original.encode()
        val decoded = HandshakeResponse.decode(encoded)

        assertEquals(original.protocolVersion, decoded.protocolVersion)
        assertEquals(original.accepted, decoded.accepted)
        assertEquals(original.deviceName, decoded.deviceName)
        assertEquals(original.displayWidth, decoded.displayWidth)
        assertEquals(original.displayHeight, decoded.displayHeight)
        assertEquals(original.virtualDisplayId, decoded.virtualDisplayId)
        assertEquals(original.adbPort, decoded.adbPort)
        assertEquals(original.vdServerJarPath, decoded.vdServerJarPath)
        assertEquals(original.connectionMethod, decoded.connectionMethod)
        assertEquals(original.vdDpi, decoded.vdDpi)
        assertEquals(original.vdWidth, decoded.vdWidth)
        assertEquals(original.vdHeight, decoded.vdHeight)
        assertEquals(original.supportedFeatures, decoded.supportedFeatures)
    }

    /**
     * 旧对端兼容：payload 在 vdDpi 之后截断（老手机没编 vdWidth/vdHeight，
     * 也没有 S1 新增的 supportedFeatures）时必须全部解出 0，而不是抛
     * BufferUnderflow。0 = 不支持音频，是安全的回退方向。
     */
    @Test
    fun testHandshakeResponseTrailingFieldsDefaultToZeroOnLegacyPayload() {
        val full = HandshakeResponse(
            accepted = true,
            deviceName = "OldPhone",
            displayWidth = 1280,
            displayHeight = 720,
            vdDpi = 200,
            vdWidth = 3192,
            vdHeight = 1794,
            supportedFeatures = FEATURE_VIDEO or FEATURE_AUDIO,
        ).encode()
        // 截到 vdDpi 字段末尾（丢弃 vdWidth/vdHeight 两个 4B + supportedFeatures 4B）
        val legacy = full.copyOfRange(0, full.size - 12)
        val decoded = HandshakeResponse.decode(legacy)

        assertEquals(200, decoded.vdDpi)
        assertEquals(0, decoded.vdWidth)
        assertEquals(0, decoded.vdHeight)
        assertEquals(0, decoded.supportedFeatures)
    }

    /**
     * 中间版本兼容：S1 之前 main 上的手机已经会编 vdWidth/vdHeight，但尚无
     * trailing supportedFeatures 这 4 字节。新解码器读不到它必须回退 0，
     * 不能把前面的 vdHeight 当能力位，也不能抛异常。
     */
    @Test
    fun testHandshakeResponseMissingTrailingAudioFeatureDecodesAsZero() {
        val full = HandshakeResponse(
            accepted = true,
            deviceName = "PreS1Phone",
            displayWidth = 1280,
            displayHeight = 720,
            vdWidth = 3192,
            vdHeight = 1794,
            supportedFeatures = FEATURE_AUDIO,
        ).encode()
        val preS1 = full.copyOfRange(0, full.size - 4)
        val decoded = HandshakeResponse.decode(preS1)

        assertEquals(3192, decoded.vdWidth)
        assertEquals(1794, decoded.vdHeight)
        assertEquals(0, decoded.supportedFeatures)
    }

    @Test
    fun testHandshakeResponseUnsignedLength() {
        val buf = ByteBuffer.allocate(100).order(ByteOrder.BIG_ENDIAN)
        buf.putInt(PROTOCOL_VERSION)
        buf.put(1.toByte()) // accepted
        buf.putShort(0x8002.toShort()) // nameLen with sign bit
        val data = buf.array()

        try {
            HandshakeResponse.decode(data)
            fail("Expected ProtocolDecodeException")
        } catch (e: NegativeArraySizeException) {
            fail("NegativeArraySizeException thrown: signed short was not masked to unsigned!")
        } catch (e: ProtocolDecodeException) {
            // Expected
        }
    }

    @Test
    fun testAppListMessageRoundTrip() {
        val apps = listOf(
            AppInfo("com.example.app1", "App One", AppCategory.MUSIC, iconPng = byteArrayOf(10, 20), iconHash = "hash1"),
            AppInfo("com.example.app2", "App Two", AppCategory.NAVIGATION, iconPng = byteArrayOf(), iconHash = ""),
        )
        val original = AppListMessage(apps)
        val encoded = original.encode()
        val decoded = AppListMessage.decode(encoded)

        assertEquals(2, decoded.apps.size)
        assertEquals("com.example.app1", decoded.apps[0].packageName)
        assertEquals("App One", decoded.apps[0].appName)
        assertEquals(AppCategory.MUSIC, decoded.apps[0].category)
        assertArrayEquals(byteArrayOf(10, 20), decoded.apps[0].iconPng)
        assertEquals("hash1", decoded.apps[0].iconHash)

        assertEquals("com.example.app2", decoded.apps[1].packageName)
        assertEquals("App Two", decoded.apps[1].appName)
        assertEquals(AppCategory.NAVIGATION, decoded.apps[1].category)
    }

    @Test
    fun testMediaMetadataRoundTrip() {
        val original = MediaMetadata(
            title = "Song Title",
            artist = "Artist Name",
            album = "Album Name",
            durationMs = 210000L,
        )
        val encoded = original.encode()
        val decoded = MediaMetadata.decode(encoded)

        assertEquals(original.title, decoded.title)
        assertEquals(original.artist, decoded.artist)
        assertEquals(original.album, decoded.album)
        assertEquals(original.durationMs, decoded.durationMs)
    }

    @Test
    fun testAppInfoDataMessageRoundTrip() {
        val original = AppInfoDataMessage(
            packageName = "com.test.app",
            appName = "Test App",
            versionName = "1.0",
            versionCode = 100L,
            installTime = 1234567890L,
            targetSdk = 33,
        )
        val encoded = original.encode()
        val decoded = AppInfoDataMessage.decode(encoded)
        assertEquals(original.packageName, decoded.packageName)
        assertEquals(original.appName, decoded.appName)
        assertEquals(original.versionName, decoded.versionName)
        assertEquals(original.versionCode, decoded.versionCode)
        assertEquals(original.installTime, decoded.installTime)
        assertEquals(original.targetSdk, decoded.targetSdk)
    }

    @Test
    fun testHandshakeRequestTruncatedAfterDeviceNameThrowsProtocolDecodeException() {
        val buf = ByteBuffer.allocate(4 + 2 + 4 + 4).order(ByteOrder.BIG_ENDIAN)
        buf.putInt(PROTOCOL_VERSION)
        buf.putShort(4)
        buf.put("Test".toByteArray(Charsets.UTF_8))
        buf.putInt(1080)
        val data = buf.array()

        try {
            HandshakeRequest.decode(data)
            fail("Expected ProtocolDecodeException")
        } catch (e: ProtocolDecodeException) {
            // Expected
        }
    }

    @Test
    fun testHandshakeResponseTruncatedAfterDeviceNameThrowsProtocolDecodeException() {
        val buf = ByteBuffer.allocate(4 + 1 + 2 + 4 + 4).order(ByteOrder.BIG_ENDIAN)
        buf.putInt(PROTOCOL_VERSION)
        buf.put(1.toByte())
        buf.putShort(4)
        buf.put("Test".toByteArray(Charsets.UTF_8))
        buf.putInt(1920)
        val data = buf.array()

        try {
            HandshakeResponse.decode(data)
            fail("Expected ProtocolDecodeException")
        } catch (e: ProtocolDecodeException) {
            // Expected
        }
    }

    @Test
    fun testHandshakeResponseTruncatedOptionalIntsHandledGracefully() {
        val buf = ByteBuffer.allocate(4 + 1 + 2 + 4 + 4 + 4 + 2).order(ByteOrder.BIG_ENDIAN)
        buf.putInt(PROTOCOL_VERSION)
        buf.put(1.toByte())
        buf.putShort(4)
        buf.put("Test".toByteArray(Charsets.UTF_8))
        buf.putInt(1920)
        buf.putInt(1080)
        buf.putShort(0x1234.toShort())
        val data = buf.array()

        val decoded = HandshakeResponse.decode(data)
        assertEquals(-1, decoded.virtualDisplayId)
        assertEquals(Ports.ADB_PORT, decoded.adbPort)
    }

    @Test
    fun testEmptyAppListEncodesAsTwoZeroBytes() {
        val encoded = AppListMessage(emptyList()).encode()
        assertArrayEquals(byteArrayOf(0, 0), encoded)
        assertTrue(AppListMessage.decode(encoded).apps.isEmpty())
    }

    @Test
    fun testUtf8MultiByteRoundTripAcrossAllFiveEncoders() {
        val req = HandshakeRequest(
            deviceName = "车机-导航🎵",
            screenWidth = 1920,
            screenHeight = 1080,
            appVersionCode = 42,
            appVersionName = "版本-2.0-中文",
        )
        assertEquals(req, HandshakeRequest.decode(req.encode()))

        val lifecycleHex = "a".repeat(64)
        val resp = HandshakeResponse(
            accepted = true,
            deviceName = "手机-测试📱",
            displayWidth = 1920,
            displayHeight = 1080,
            vdServerJarPath = "/data/local/tmp/dilink-auto/vd-server.jar",
            allowedPackages = setOf("com.example.nav", "com.example.music"),
            vdServerJarSha256 = "0123456789abcdef",
            sessionAuthToken = "fedcba9876543210",
            lifecycleToken = lifecycleHex,
        )
        assertEquals(resp, HandshakeResponse.decode(resp.encode()))

        val appList = AppListMessage(
            listOf(
                AppInfo("com.example.nav", "高德地图🗺️", AppCategory.NAVIGATION, byteArrayOf(1, 2, 3), "哈希-1"),
                AppInfo("com.example.music", "网易云音乐🎶", AppCategory.MUSIC, ByteArray(0), "哈希-2"),
            ),
        )
        val decodedList = AppListMessage.decode(appList.encode())
        assertEquals(2, decodedList.apps.size)
        assertEquals("高德地图🗺️", decodedList.apps[0].appName)
        assertEquals("哈希-1", decodedList.apps[0].iconHash)
        assertArrayEquals(byteArrayOf(1, 2, 3), decodedList.apps[0].iconPng)
        assertEquals("网易云音乐🎶", decodedList.apps[1].appName)
        assertEquals("哈希-2", decodedList.apps[1].iconHash)

        val meta = MediaMetadata("青花瓷🎵", "周杰伦", "我很忙", 239_000L)
        assertEquals(meta, MediaMetadata.decode(meta.encode()))

        val info = AppInfoDataMessage("com.example.app", "测试应用", "1.2.3-中文", 12L, 34L, 34)
        assertEquals(info, AppInfoDataMessage.decode(info.encode()))
    }

    @Test
    fun testMultiByteUtf8OverflowThrowsIllegalArgumentException() {
        // 21,846 个中文字符在 UTF-8 下占 65,538 字节（> 0xFFFF），但 String.length 远小于 65,535
        val overflowing = "汉".repeat(21_846)
        assertThrows(IllegalArgumentException::class.java) {
            HandshakeRequest(deviceName = overflowing, screenWidth = 1080, screenHeight = 1920, appVersionCode = 1)
                .encode()
        }
        assertThrows(IllegalArgumentException::class.java) {
            HandshakeResponse(accepted = true, deviceName = overflowing, displayWidth = 1080, displayHeight = 1920)
                .encode()
        }
        assertThrows(IllegalArgumentException::class.java) {
            AppListMessage(listOf(AppInfo("com.example.a", overflowing, AppCategory.OTHER))).encode()
        }
        assertThrows(IllegalArgumentException::class.java) {
            MediaMetadata(title = overflowing, artist = "a", album = "b", durationMs = 0L).encode()
        }
        assertThrows(IllegalArgumentException::class.java) {
            AppInfoDataMessage("com.example.a", overflowing, "1.0", 1L, 1L, 33).encode()
        }
    }

    @Test
    fun testAppListMessageLargeBatchEncodeRoundTrip() {
        val icon = ByteArray(30 * 1024) { (it and 0xFF).toByte() }
        val apps = List(100) { idx ->
            AppInfo(
                packageName = "com.example.app$idx",
                appName = "应用名称-$idx",
                category = AppCategory.OTHER,
                iconPng = icon,
                iconHash = "hash-$idx",
            )
        }
        val msg = AppListMessage(apps)
        val startNs = System.nanoTime()
        val encoded = msg.encode()
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        println(
            "[MessagesTest] AppListMessage.encode(100 apps x 30KB): " +
                "${encoded.size}B in ${"%.2f".format(elapsedMs)} ms",
        )

        val decoded = AppListMessage.decode(encoded)
        assertEquals(100, decoded.apps.size)
        assertArrayEquals(icon, decoded.apps.first().iconPng)
        assertArrayEquals(icon, decoded.apps.last().iconPng)
        assertEquals("应用名称-99", decoded.apps.last().appName)
    }
}
