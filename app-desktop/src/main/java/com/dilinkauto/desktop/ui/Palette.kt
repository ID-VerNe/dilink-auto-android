package com.dilinkauto.desktop.ui

import androidx.compose.ui.graphics.Color

/**
 * 桌面端配色（audit R3-SRP-15，从 `DesktopWindow.kt` 移出）——Material 3 深色系的
 * 一个极简子集，避免额外引入 material 依赖。
 *
 * 被窗口外壳、连接向导、应用网格与显示面板共用，因此不再锁在窗口文件里。
 */
internal object Palette {
    val Backdrop = Color(0xFF0F131C)
    val SurfaceLow = Color(0xFF1A1C20)
    val Card = Color(0xFF1E2024)
    val Rail = Color(0xFF181C24)
    val CardSurface = Color(0xFF181C24)
    val ListSurface = Color(0xFF1C2028)
    val InputSurface = Color(0xFF262A33)
    val Button = Color(0xFF262A33)
    val ButtonActive = Color(0xFF31353E)
    val Border = Color(0xFF3E484F)
    val Divider = Color(0xFF3E484F)
    val Text = Color(0xFFDFE2EE)
    val TextDim = Color(0xFFBDC8D1)
    val TextMuted = Color(0xFF87929A)
    val Accent = Color(0xFF38BDF8)
    val AccentText = Color(0xFF8ED5FF)
    val OnAccent = Color(0xFF001E2C)
    val PrimaryContainer = Color(0xFF2563EB)
    val OnPrimaryContainer = Color(0xFFEEEFFF)
    val Warning = Color(0xFFFFB95F)
    val Error = Color(0xFFFFB4AB)
}
