package com.dilinkauto.server.service

import android.content.Context
import android.content.pm.PackageInfo
import android.os.Build
import android.os.SystemClock
import androidx.core.content.pm.PackageInfoCompat
import com.dilinkauto.protocol.HandshakeRequest
import com.dilinkauto.protocol.VdAreaTier

/**
 * Builds the car's [HandshakeRequest] to the phone.
 *
 * The same fields are populated at two call sites — initial connect and
 * mid-stream rotation re-handshake — so the package-version lookup and
 * device-name formatting live here once. Only the viewport dims and DPI differ
 * between the two sites; callers compute those from the current display state.
 *
 * Extracted from [CarConnectionService] to remove duplication between
 * `connectToPhone` and `onCarViewportChanged`.
 */
internal fun buildHandshakeRequest(
    context: Context,
    screenWidth: Int,
    screenHeight: Int,
    screenDpi: Int,
    targetFps: Int,
    dpiOverride: Int,
    bitrate: Int = 0,
    audioEnabled: Boolean,
    /** issue #337：文本输入桥开关（默认开）；置位才在握手 request 宣告 FEATURE_TEXT_INPUT。 */
    textInputEnabled: Boolean = true,
    /** issue #153 PB：会话级 VD 面积档位，手机建 VD 时取用；老手机忽略该尾字段。 */
    vdAreaTier: Int = VdAreaTier.AUTO,
    /**
     * issue #276：构造握手这一刻的车机时钟采样。
     *
     * 默认在构造点现采（握手帧就在这里拼装，误差只有几毫秒）；单测可注入固定值。
     * 手机用它在收到握手的同一刻建立 CarLog 跨端基准。
     */
    monoAtHandshakeMs: Long = SystemClock.elapsedRealtime(),
    wallClockAtHandshakeMs: Long = System.currentTimeMillis(),
    /** 供 JVM 单测注入 [PackageInfo]，默认从 [context] 的 PackageManager 读取。 */
    packageInfo: PackageInfo? = null,
): HandshakeRequest {
    val pi = packageInfo ?: context.packageManager.getPackageInfo(context.packageName, 0)
    // Dimensions arrive pre-aligned from the caller (CarViewport.size), because
    // on this side the nav bar makes the correct direction "widen the bar" —
    // the opposite of the desktop's floor. Aligning again here would undo it.
    return HandshakeRequest.builder()
        .deviceName("DiLink-${Build.MODEL}")
        .screenSize(screenWidth, screenHeight)
        .screenDpi(screenDpi)
        .appVersionCode(PackageInfoCompat.getLongVersionCode(pi).toInt())
        .targetFps(targetFps)
        .appVersionName(pi.versionName ?: "")
        .dpiOverride(dpiOverride)
        .bitrate(bitrate)
        .vdAreaTier(vdAreaTier)
        // issue #276：车机单调时钟 + 墙钟随握手下发，手机据此换算 CAR_LOG 回传延迟。
        .clockAtHandshake(monoAtHandshakeMs, wallClockAtHandshakeMs)
        // 按用户开关声明音频位（issue #72）：只有确实打开了「音频镜像」的车机才
        // advertise FEATURE_AUDIO，避免向手机假广告一个用户并不想要的 9640 通道。
        // 位拼装在 [carRequestFeatures]，纯函数、已单测。
        .supportedFeatures(carRequestFeatures(audioEnabled, textInputEnabled))
        .build()
}
