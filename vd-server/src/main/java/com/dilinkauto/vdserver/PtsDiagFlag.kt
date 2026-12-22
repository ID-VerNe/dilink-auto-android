package com.dilinkauto.vdserver

/**
 * issue #370 follow-up：诊断采样开关解析纯函数。
 *
 * 载体优先级：进程环境变量 `DILINK_DIAG_PTS` 优先；未设（null）时回退到标记文件
 * `/sdcard/DiLinkAuto/diag_pts`。关闭条件：env 未设 / `=0` / 空白 / 文件不存在 /
 * 文件内容为 `0`；空文件视为开启。文件存在性与内容由引擎侧注入，本对象不碰 IO。
 */
internal object PtsDiagFlag {

    /** 诊断标记文件路径（与 `vd-server.log` 同目录，shell UID 可写、引擎 shell 进程可读）。 */
    const val MARKER_PATH = "/sdcard/DiLinkAuto/diag_pts"

    /**
     * @param env 环境变量 `DILINK_DIAG_PTS` 原始值；null = 未设置
     * @param markerExists 标记文件是否存在
     * @param markerContent 标记文件内容；null = 不存在或读不到
     */
    fun enabled(env: String?, markerExists: Boolean, markerContent: String?): Boolean {
        if (env != null && env.isNotBlank()) return env.trim() != "0"
        if (markerExists) return markerContent?.trim() != "0"
        return false
    }
}
