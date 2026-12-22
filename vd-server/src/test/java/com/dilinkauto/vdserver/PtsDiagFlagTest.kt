package com.dilinkauto.vdserver

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * issue #370 follow-up：诊断采样开关解析纯函数契约。
 *
 * 载体优先级：进程环境变量 `DILINK_DIAG_PTS` 优先；未设（null）时回退到标记文件
 * `/sdcard/DiLinkAuto/diag_pts`。未设 / `=0` / 空白 / 文件不存在 / 文件内容为 `0` 均为关闭；
 * 空文件视为开启。开关读取不碰 EGL/Android，文件存在性与内容由引擎侧注入。
 */
class PtsDiagFlagTest {

    @Test
    fun `env unset and marker absent is off`() {
        assertFalse(PtsDiagFlag.enabled(env = null, markerExists = false, markerContent = null))
    }

    @Test
    fun `env zero wins over an on marker file`() {
        assertFalse(PtsDiagFlag.enabled(env = "0", markerExists = true, markerContent = "1"))
    }

    @Test
    fun `env one enables even without marker`() {
        assertTrue(PtsDiagFlag.enabled(env = "1", markerExists = false, markerContent = null))
    }

    @Test
    fun `empty marker file is on`() {
        assertTrue(PtsDiagFlag.enabled(env = null, markerExists = true, markerContent = null))
        assertTrue(PtsDiagFlag.enabled(env = null, markerExists = true, markerContent = ""))
    }

    @Test
    fun `marker file with zero content is off`() {
        assertFalse(PtsDiagFlag.enabled(env = null, markerExists = true, markerContent = "0"))
    }

    @Test
    fun `marker file with one content is on`() {
        assertTrue(PtsDiagFlag.enabled(env = null, markerExists = true, markerContent = "1"))
    }

    @Test
    fun `blank-wrapped zero is off`() {
        assertFalse(PtsDiagFlag.enabled(env = " 0 ", markerExists = true, markerContent = "1"))
    }
}
