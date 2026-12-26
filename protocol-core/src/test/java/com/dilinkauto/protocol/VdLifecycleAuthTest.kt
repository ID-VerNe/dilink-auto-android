package com.dilinkauto.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 生命周期通道 256-bit 会话令牌协议单测：
 * 覆盖令牌生成、常量时间校验、十六进制编解码、HandshakeResponse 尾字段透传与脱敏、
 * 以及 VdDeploy 环境变量注入与防注入校验。
 */
class VdLifecycleAuthTest {

    @Test
    fun `generateAuthToken 生成 32 字节且每次随机不重复`() {
        val t1 = VdLifecycle.generateAuthToken()
        val t2 = VdLifecycle.generateAuthToken()
        assertEquals(VdLifecycle.AUTH_TOKEN_BYTES, t1.size)
        assertEquals(VdLifecycle.AUTH_TOKEN_BYTES, t2.size)
        assertFalse("两次生成的 256-bit 令牌不应相同", t1.contentEquals(t2))
    }

    @Test
    fun `verifyAuthToken 常量时间校验接受相同 32 字节并拒绝错字节或错长度`() {
        val token = VdLifecycle.generateAuthToken()
        val sameCopy = token.copyOf()
        val flipped = token.copyOf().apply { this[31] = (this[31].toInt() xor 0x01).toByte() }
        val shortToken = token.copyOf(16)

        assertTrue(VdLifecycle.verifyAuthToken(token, sameCopy))
        assertFalse(VdLifecycle.verifyAuthToken(token, flipped))
        assertFalse(VdLifecycle.verifyAuthToken(token, shortToken))
        assertFalse(VdLifecycle.verifyAuthToken(shortToken, token))
    }

    @Test
    fun `encodeAuthTokenHex 与 decodeAuthTokenHex 往返一致并拒绝非法输入`() {
        val raw = VdLifecycle.generateAuthToken()
        val hex = VdLifecycle.encodeAuthTokenHex(raw)
        assertEquals(64, hex.length)
        assertTrue(hex.all { it in '0'..'9' || it in 'a'..'f' })

        val decoded = VdLifecycle.decodeAuthTokenHex(hex)
        assertNotNull(decoded)
        assertArrayEquals(raw, decoded)

        // 支持大写十六进制输入
        assertArrayEquals(raw, VdLifecycle.decodeAuthTokenHex(hex.uppercase()))

        // 非法长度、非十六进制、空值、shell 注入串一律返回 null
        assertNull(VdLifecycle.decodeAuthTokenHex(null))
        assertNull(VdLifecycle.decodeAuthTokenHex(""))
        assertNull(VdLifecycle.decodeAuthTokenHex("abcd"))
        assertNull(VdLifecycle.decodeAuthTokenHex("g".repeat(64)))
        assertNull(VdLifecycle.decodeAuthTokenHex(hex.dropLast(1) + ";"))
    }

    @Test
    fun `HandshakeResponse 往返携带 lifecycleToken 且 toString 脱敏`() {
        val tokenHex = VdLifecycle.encodeAuthTokenHex(VdLifecycle.generateAuthToken())
        val resp = HandshakeResponse(
            accepted = true,
            deviceName = "TestPhone",
            displayWidth = 1920,
            displayHeight = 1080,
            vdServerJarPath = VdDeploy.JAR_PATH,
            connectionMethod = CONNECTION_METHOD_USB_ADB,
            vdDpi = 240,
            vdWidth = 1920,
            vdHeight = 1080,
            supportedFeatures = FEATURE_VIDEO,
            allowedPackages = setOf("com.example.nav"),
            lifecycleToken = tokenHex,
        )

        val decoded = HandshakeResponse.decode(resp.encode())
        assertEquals(tokenHex, decoded.lifecycleToken)
        assertEquals(setOf("com.example.nav"), decoded.allowedPackages)
        assertFalse("toString 不得泄露令牌明文", resp.toString().contains(tokenHex))
        assertTrue("toString 应标注脱敏", resp.toString().contains("<redacted>"))
    }

    @Test
    fun `HandshakeResponse 丢弃非法 lifecycleToken 防止经线协议注入`() {
        val resp = HandshakeResponse(
            accepted = true,
            deviceName = "TestPhone",
            displayWidth = 1920,
            displayHeight = 1080,
            lifecycleToken = "evil; rm -rf /",
        )
        val decoded = HandshakeResponse.decode(resp.encode())
        assertEquals("", decoded.lifecycleToken)
    }

    @Test
    fun `VdDeploy commandLine 与 buildDeployPlan 经环境变量注入合法令牌且不进 argv`() {
        val tokenHex = VdLifecycle.encodeAuthTokenHex(VdLifecycle.generateAuthToken())
        val expectedEnv = "${VdLifecycle.ENV_LIFECYCLE_TOKEN}='$tokenHex' "

        val bgPlan = VdDeploy.buildDeployPlan(
            jarPath = VdDeploy.JAR_PATH,
            logPath = VdDeploy.LOG_PATH,
            vdWidth = 1920,
            vdHeight = 1080,
            dpi = 240,
            encodeWidth = 1920,
            encodeHeight = 1080,
            phoneHost = "127.0.0.1",
            fps = 30,
            background = true,
            lifecycleTokenHex = tokenHex,
        )
        assertTrue("Shizuku 后台命令应包含环境变量", bgPlan.launchCommand.contains(expectedEnv))
        assertTrue("Shizuku 后台命令仍使用 setsid", bgPlan.launchCommand.contains("${expectedEnv}setsid app_process "))
        assertFalse("令牌绝不能出现在 argv 中", bgPlan.args.contains(tokenHex))

        val fgPlan = VdDeploy.buildDeployPlan(
            jarPath = VdDeploy.JAR_PATH,
            logPath = VdDeploy.LOG_PATH,
            vdWidth = 1920,
            vdHeight = 1080,
            dpi = 240,
            encodeWidth = 1920,
            encodeHeight = 1080,
            phoneHost = "127.0.0.1",
            fps = 30,
            background = false,
            lifecycleTokenHex = tokenHex,
        )
        assertTrue("ADB 前台命令应包含环境变量", fgPlan.launchCommand.contains(expectedEnv))
        assertTrue("ADB 前台命令仍使用 exec", fgPlan.launchCommand.contains("${expectedEnv}exec app_process "))
        assertFalse("令牌绝不能出现在 argv 中", fgPlan.args.contains(tokenHex))

        // 非法令牌必须被忽略，绝不能拼进 shell 命令
        val evilCmd = VdDeploy.commandLine(
            jarPath = VdDeploy.JAR_PATH,
            logPath = VdDeploy.LOG_PATH,
            args = "args",
            background = false,
            lifecycleTokenHex = "bad'; id; '",
        )
        assertFalse(evilCmd.contains(VdLifecycle.ENV_LIFECYCLE_TOKEN))
    }
}
