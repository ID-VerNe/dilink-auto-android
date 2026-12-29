package com.dilinkauto.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * VdDeploy 常量与命令串锁定测试。
 * （commandLine / shellQuote / buildDeployPlan 已由 VdDeployCommandLineTest 覆盖。）
 *
 * kill/stop/probe 里的 [P]ipelineServer 括号技巧"防 pkill -f 误杀包裹 shell 自身"。
 *
 * 停止协议（2026-10-10 重写）：ART 的 app_process 收 SIGTERM 直接终止、**不跑
 * shutdown hook**（MI 9 实测 cleanup 零执行），所以"请引擎优雅退出"改走哨兵
 * 文件（[VdDeploy.gracefulStopCommand] 写、引擎 watchdog 消费）——graceful 命令
 * 必须**瞬时返回**（含等待循环会让 transport 超时截断请求），等待与 -9 兜底
 * 全在 Kotlin 侧。这几条都是"改一行就静默回归"的关键契约，逐字锁死。
 *
 * 探活（同日）：`pkill -0` 在 toybox 0.8.11-android 上报 `bad -L '0'` 恒失败，
 * 两个 probe 都改用 `pgrep -f`（与 `pkill -f` 同一 toybox 源码，可用性等价）。
 */
class VdDeployConstantsTest {

    @Test
    fun `process pattern and main class are pinned`() {
        assertEquals("[P]ipelineServer", VdDeploy.PROCESS_PATTERN)
        assertEquals("com.dilinkauto.vdserver.PipelineServer", VdDeploy.MAIN_CLASS)
    }

    @Test
    fun `paths are the documented constants`() {
        assertEquals("/data/local/tmp/dilink-auto", VdDeploy.JAR_DIR_PATH)
        assertEquals("/data/local/tmp/dilink-auto", VdDeploy.STATE_DIR_PATH)
        assertEquals("/data/local/tmp/dilink-auto/vd-server.jar", VdDeploy.JAR_PATH)
        assertFalse("可执行 JAR 不得位于 /sdcard/ 共享存储", VdDeploy.JAR_PATH.startsWith("/sdcard/"))
        assertEquals("/data/local/tmp/dilink-auto/vd-server.ime", VdDeploy.IME_SNAPSHOT_PATH)
        assertFalse("IME 快照不得位于 /sdcard/ 共享存储", VdDeploy.IME_SNAPSHOT_PATH.startsWith("/sdcard/"))
        assertEquals("/sdcard/DiLinkAuto/vd-server.log", VdDeploy.LOG_PATH)
    }

    @Test
    fun `jar path validation accepts only shell-private directory and rejects sdcard`() {
        assertTrue(VdDeploy.isValidJarPath(VdDeploy.JAR_PATH))
        assertTrue(VdDeploy.isValidJarPath("/data/local/tmp/dilink-auto/vd-server-v2.jar"))
        assertEquals(VdDeploy.JAR_PATH, VdDeploy.sanitizeJarPath(""))
        assertEquals(VdDeploy.JAR_PATH, VdDeploy.sanitizeJarPath("   "))
        assertEquals(VdDeploy.JAR_PATH, VdDeploy.sanitizeJarPath("  ${VdDeploy.JAR_PATH}\n"))

        val rejected = listOf(
            "/sdcard/DiLinkAuto/vd-server.jar",
            "/sdcard/evil.jar",
            "/storage/emulated/0/DiLinkAuto/vd-server.jar",
            "/data/local/tmp/evil.jar",
            "/data/local/tmp/dilink-auto/../evil.jar",
            "/data/local/tmp/dilink-auto/sub/vd-server.jar",
            "/data/local/tmp/dilink-autoX/vd-server.jar",
            "/data/local/tmp/dilink-auto/not-a-jar.txt",
            "vd-server.jar",
        )
        for (bad in rejected) {
            assertFalse("应拒绝非法 JAR 路径: $bad", VdDeploy.isValidJarPath(bad))
            var threw = false
            try {
                VdDeploy.sanitizeJarPath(bad)
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("sanitizeJarPath 应抛异常拒绝: $bad", threw)
        }
    }

    @Test
    fun `staging and verification commands enforce 0700 0600 sha256sum and atomic mv`() {
        val sha = "a".repeat(64)
        val stageCmd = VdDeploy.stageJarFromStdinCommand(sha)
        assertTrue("应设置 umask 077: $stageCmd", stageCmd.contains("umask 077"))
        assertTrue("目录必须 0700: $stageCmd", stageCmd.contains("chmod 0700 '${VdDeploy.JAR_DIR_PATH}'"))
        assertTrue("文件必须 0600: $stageCmd", stageCmd.contains("chmod 0600"))
        assertTrue("必须在 shell 内核验 sha256sum: $stageCmd", stageCmd.contains("sha256sum"))
        assertTrue("必须比对期望摘要: $stageCmd", stageCmd.contains("'$sha'"))
        assertTrue("必须原子 mv 替换: $stageCmd", stageCmd.contains("mv -f"))
        assertTrue("失败必须 fail-closed exit 1: $stageCmd", stageCmd.contains("exit 1"))

        val verifyCmd = VdDeploy.verifyJarSha256Command(sha)
        assertTrue(verifyCmd.contains("sha256sum '${VdDeploy.JAR_PATH}'"))
        assertTrue(verifyCmd.contains("'$sha'"))
        assertTrue(verifyCmd.contains("|| exit 1"))
    }

    @Test
    fun `stage command with exactBytes reads exact byte count via head and keeps fail-closed checks`() {
        // issue #470：车机经 ADB shell 流写 stdin 时用 head -c N 读满即退出，不依赖 CLSE 当 EOF。
        val sha = "b".repeat(64)
        val exactCmd = VdDeploy.stageJarFromStdinCommand(sha, exactBytes = 1_403_022)
        assertTrue("exactBytes 版本必须用 head -c N 读精确字节数: $exactCmd", exactCmd.contains("head -c 1403022 > \"\$tmp\""))
        assertFalse("exactBytes 版本不得再用 cat 读至 EOF: $exactCmd", exactCmd.contains("(cat > "))
        assertTrue("仍须校验 sha256sum: $exactCmd", exactCmd.contains("sha256sum"))
        assertTrue("仍须比对期望摘要: $exactCmd", exactCmd.contains("'$sha'"))
        assertTrue("仍须原子 mv: $exactCmd", exactCmd.contains("mv -f"))
        assertTrue("仍须输出 STAGE_OK 标记: $exactCmd", exactCmd.contains(VdDeploy.STAGE_OK_MARKER))
        assertTrue("失败仍须 fail-closed exit 1: $exactCmd", exactCmd.contains("exit 1"))

        val defaultCmd = VdDeploy.stageJarFromStdinCommand(sha)
        assertTrue(
            "exactBytes=null 仅作兼容分支保持 cat 读至 EOF（Shizuku 必须传 exactBytes，issue #523）: $defaultCmd",
            defaultCmd.contains("(cat > \"\$tmp\""),
        )
        assertFalse("默认路径不得引入 head -c: $defaultCmd", defaultCmd.contains("head -c"))
    }

    @Test
    fun `writeFileFromStdinCommand uses head exact byte count and shell quotes destination`() {
        // issue #523：Shizuku 的 PFD 关闭不落 fd，依赖 EOF 的 cat 会卡到 30s 超时。
        val cmd = VdDeploy.writeFileFromStdinCommand("/data/local/tmp/update.apk", 12_345_678L)
        assertEquals("head -c 12345678 > '/data/local/tmp/update.apk'", cmd)
        assertFalse("不得依赖 cat 等 EOF: $cmd", cmd.contains("cat "))

        val quoted = VdDeploy.writeFileFromStdinCommand("/data/local/tmp/it's a file.apk", 7L)
        assertEquals("head -c 7 > '/data/local/tmp/it'\\''s a file.apk'", quoted)

        for (bad in listOf(0L, -1L)) {
            var threw = false
            try {
                VdDeploy.writeFileFromStdinCommand("/data/local/tmp/update.apk", bad)
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("exactBytes=$bad 必须被拒绝", threw)
        }
        for (badPath in listOf("", "   ", "/data/local/tmp/a\u0000b")) {
            var threw = false
            try {
                VdDeploy.writeFileFromStdinCommand(badPath, 1L)
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("非法目标路径必须被拒绝: $badPath", threw)
        }
    }

    @Test
    fun `stage command rejects non-positive exactBytes and keeps path sha whitelist`() {
        val sha = "c".repeat(64)
        for (bad in listOf(0, -1)) {
            var threw = false
            try {
                VdDeploy.stageJarFromStdinCommand(sha, exactBytes = bad)
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("exactBytes=$bad 必须被拒绝", threw)
        }
        var threwPath = false
        try {
            VdDeploy.stageJarFromStdinCommand(sha, "/sdcard/DiLinkAuto/vd-server.jar", exactBytes = 16)
        } catch (_: IllegalArgumentException) {
            threwPath = true
        }
        assertTrue("exactBytes 版本仍必须拒绝 /sdcard 路径", threwPath)
        var threwSha = false
        try {
            VdDeploy.stageJarFromStdinCommand("deadbeef", exactBytes = 16)
        } catch (_: IllegalArgumentException) {
            threwSha = true
        }
        assertTrue("exactBytes 版本仍必须拒绝非法摘要", threwSha)
    }

    @Test
    fun `kill commands locate with pgrep and kill by pid, never pkill -f`() {
        // 2026-10-10 MI 9 实测：`pkill -f` 会连发起它的 wrapper shell 一起杀
        // （adb 返回 137），"这次 kill 命中没有"从此不可读。强杀改用与探针同一套
        // 定位逻辑（pgrep -f），再按 pid kill。这两条断言是防止"顺手改回 pkill"的护栏。
        for (cmd in listOf(VdDeploy.killCommand, VdDeploy.killCommandForce)) {
            assertFalse("不得使用 pkill -f: $cmd", cmd.contains("pkill"))
            assertTrue("必须用 pgrep -f 定位: $cmd", cmd.contains("pgrep -f \"[P]ipelineServer\""))
            assertTrue("必须按 pid kill: $cmd", cmd.contains("kill "))
            assertTrue("没东西可杀不算失败: $cmd", cmd.endsWith("exit 0"))
        }
        assertTrue(VdDeploy.killCommandForce.contains("kill -9"))
        assertTrue(VdDeploy.killCommand.contains("kill -TERM"))
    }

    @Test
    fun `kill commands loop over the located pids and never use the bare name`() {
        val cmd = VdDeploy.killCommandForce
        assertTrue("必须遍历 pgrep 的结果: $cmd", cmd.contains("for p in \$(pgrep -f"))
        assertTrue("kill 的目标必须是循环变量: $cmd", cmd.contains("kill -9 \$p"))
        // 不能出现裸名（会匹配到包裹 shell 自身的 cmdline）
        assertFalse(cmd.contains("PipelineServer") && !cmd.contains("[P]"))
    }

    @Test
    fun `stop request path lives under the shell-private state dir`() {
        assertEquals("/data/local/tmp/dilink-auto/stop-request", VdDeploy.STOP_REQUEST_PATH)
        assertTrue(VdDeploy.STOP_REQUEST_PATH.startsWith(VdDeploy.STATE_DIR_PATH))
        assertFalse("停止哨兵不得位于 /sdcard/ 共享存储", VdDeploy.STOP_REQUEST_PATH.startsWith("/sdcard/"))
        // issue #180 第三版：token 决定各自的哨兵文件名，旧格式固定名保持同名兼容。
        assertEquals("stop-request", VdDeploy.stopRequestName(null))
        assertEquals("stop-request", VdDeploy.stopRequestName("-"))
        assertEquals("/data/local/tmp/dilink-auto/stop-request-AbC123", VdDeploy.stopRequestPath("AbC123"))
        assertEquals(VdDeploy.STOP_REQUEST_PATH, VdDeploy.stopRequestPath("a/b"))
        assertTrue(VdDeploy.isValidSessionToken("AbC123_-xyz"))
        assertFalse(VdDeploy.isValidSessionToken(""))
        assertFalse(VdDeploy.isValidSessionToken("-"))
        assertFalse(VdDeploy.isValidSessionToken("a".repeat(65)))
        assertFalse(VdDeploy.isValidSessionToken("a b"))
    }

    @Test
    fun `generated session tokens are unique and shell safe`() {
        val tokens = (1..64).map { VdDeploy.newSessionToken() }
        assertEquals("token 必须互不相同（旧会话哨兵才不可能命中新会话）", 64, tokens.toSet().size)
        assertTrue("token 必须落在允许的字符集内", tokens.all { VdDeploy.isValidSessionToken(it) })
    }

    @Test
    fun `graceful stop command writes the session sentinel atomically and returns immediately`() {
        val cmd = VdDeploy.gracefulStopCommand("AbC123")
        assertTrue("必须先准备 shell 私有目录: $cmd", cmd.contains(VdDeploy.prepareJarDirCommand()))
        assertTrue("必须设置 umask 077: $cmd", cmd.contains("umask 077"))
        assertTrue("必须拒绝目标符号链接: $cmd", cmd.contains("[ ! -L \"\$p\" ]"))
        assertTrue("必须拒绝临时文件符号链接: $cmd", cmd.contains("[ ! -L \"\$tmp\" ]"))
        assertTrue("mv 前必须收紧临时文件为 0600: $cmd", cmd.contains("chmod 0600 \"\$tmp\""))
        assertTrue("必须写本会话专属文件: $cmd", cmd.contains("p=${VdDeploy.stopRequestPath("AbC123")}"))
        assertTrue("必须用同目录 temp + mv 原子替换: $cmd", cmd.contains("mv -f \"\$tmp\" \"\$p\""))
        assertFalse(
            "不得直接重定向进哨兵（会让并发读者读到空半成品）: $cmd",
            cmd.contains("> ${VdDeploy.stopRequestPath("AbC123")}"),
        )
        assertTrue(cmd.endsWith("exit 0"))
        // 瞬时契约：不得含任何等待——transport 的 shell 超时最紧只有 5s，
        // 命令内等待会被超时截断、请求半途而废。
        assertFalse(cmd.contains("sleep"))
        assertFalse(cmd.contains("pkill"))
    }

    /** 无 token（老客户端/老脚本）回退旧格式固定名 + 内容寻址。 */
    @Test
    fun `graceful stop command falls back to the legacy sentinel without a token`() {
        val cmd = VdDeploy.gracefulStopCommand()
        assertTrue("无 token 必须写固定名: $cmd", cmd.contains("p=${VdDeploy.STOP_REQUEST_PATH}"))
        assertEquals("/data/local/tmp/dilink-auto/vd-server.pid", VdDeploy.PID_PATH)
        assertFalse("PID 文件不得位于 /sdcard/ 共享存储", VdDeploy.PID_PATH.startsWith("/sdcard/"))
        assertTrue(
            "必须把 pid 文件内容抄进哨兵（旧格式内容寻址）: $cmd",
            cmd.contains("cat ${VdDeploy.PID_PATH} > \"\$tmp\""),
        )
        assertFalse("不得再出现 `cat pid > 哨兵`（非原子）", cmd.contains("cat ${VdDeploy.PID_PATH} > ${VdDeploy.STOP_REQUEST_PATH}"))
    }

    /**
     * 启动前置清场用 `gracefulStopAnyCommand`：读设备上的会话文件（新引擎）或回退固定名
     * （老引擎）。它只允许用在"新引擎还没启动"的位置。
     */
    @Test
    fun `graceful stop any command reads the session file and falls back to the legacy path`() {
        val cmd = VdDeploy.gracefulStopAnyCommand
        assertEquals("/data/local/tmp/dilink-auto/vd-server.session", VdDeploy.SESSION_TOKEN_PATH)
        assertFalse("会话 token 文件不得位于 /sdcard/ 共享存储", VdDeploy.SESSION_TOKEN_PATH.startsWith("/sdcard/"))
        assertTrue("必须先准备 shell 私有目录: $cmd", cmd.contains(VdDeploy.prepareJarDirCommand()))
        assertTrue("必须拒绝会话 token 符号链接: $cmd", cmd.contains("[ ! -L ${VdDeploy.SESSION_TOKEN_PATH} ]"))
        assertTrue("必须读会话 token: $cmd", cmd.contains("head -c 64 ${VdDeploy.SESSION_TOKEN_PATH}"))
        assertTrue("token 必须做字符集校验（会拼进文件名）: $cmd", cmd.contains("*[!A-Za-z0-9_-]*"))
        assertTrue(
            "token 合法时写会话哨兵: $cmd",
            cmd.contains("p=${VdDeploy.STATE_DIR_PATH}/${VdDeploy.STOP_REQUEST_PREFIX}-\$t"),
        )
        assertTrue("token 缺失时回退固定名: $cmd", cmd.contains("p=${VdDeploy.STOP_REQUEST_PATH}"))
        assertTrue("mv 前必须收紧临时文件为 0600: $cmd", cmd.contains("chmod 0600 \"\$tmp\""))
        assertTrue("同样是原子替换: $cmd", cmd.contains("mv -f \"\$tmp\" \"\$p\""))
        assertTrue(cmd.endsWith("exit 0"))
        assertFalse(cmd.contains("sleep"))
    }

    @Test
    fun `probe command prints Y and N not exit codes`() {
        assertTrue(VdDeploy.PROBE_COMMAND.contains("echo Y"))
        assertTrue(VdDeploy.PROBE_COMMAND.contains("echo N"))
        assertTrue(VdDeploy.PROBE_COMMAND.contains("pgrep -f"))
        // toybox 0.8.11 拒收 `pkill -0`（bad -L '0'，恒 rc=1）→ 探针恒 GONE、
        // 退出等待空转。这条护栏防止任何人"顺手改回"。
        assertFalse(VdDeploy.PROBE_COMMAND.contains("pkill -0"))
    }

    @Test
    fun `probe exit code command uses exit zero one and no echo`() {
        assertTrue(VdDeploy.PROBE_EXIT_CODE_COMMAND.contains("exit 0"))
        assertTrue(VdDeploy.PROBE_EXIT_CODE_COMMAND.contains("exit 1"))
        assertFalse(VdDeploy.PROBE_EXIT_CODE_COMMAND.contains("echo"))
        assertTrue(VdDeploy.PROBE_EXIT_CODE_COMMAND.contains("pgrep -f"))
        assertFalse(VdDeploy.PROBE_EXIT_CODE_COMMAND.contains("pkill -0"))
    }
}
