package com.dilinkauto.desktop.ui

import androidx.compose.ui.graphics.Color

/**
 * 桌面端配色（audit R3-SRP-15，从 `DesktopWindow.kt` 移出）——Material 3 深色系的
 * 一个极简子集，避免额外引入 material 依赖。
 *
 * 被窗口外壳、应用网格与显示面板共用，因此不再锁在窗口文件里。
 */
internal object Palette {
    val Backdrop = Color(0xFF111317)
    val SurfaceLow = Color(0xFF1A1C20)
    val Card = Color(0xFF1E2024)
    val Rail = Color(0xFF1E2024)
    val Button = Color(0xFF282A2E)
    val ButtonActive = Color(0xFF333539)
    val Divider = Color(0xFF434655)
    val Text = Color(0xFFE2E2E8)
    val TextDim = Color(0xFFC3C6D7)
    val Accent = Color(0xFF4C8DFF)
    val Border = Color(0xFF7E7E8C)

    /** 高对比度焦点环颜色（#FFFFFF）：满足 WCAG 2.2 SC 1.4.11。 */
    val FocusRing = Color(0xFFFFFFFF)

    // 兼容早期命名/语义化别名
    val CardSurface = Card
    val ListSurface = Card
    val InputSurface = Button
    val TextMuted = TextDim
    val AccentText = Accent
    val OnAccent = Backdrop
    val Error = Color(0xFFFFB4AB)

    @Suppress("MagicNumber")
    val DangerContainer = Color(0xFFB91C1C)

    @Suppress("MagicNumber")
    val OnDangerContainer = Color(0xFFFFFFFF)
    val PrimaryContainer = Color(0xFF2563EB)
    val OnPrimaryContainer = Color(0xFFEEEFFF)
    val Warning = Color(0xFFFFB95F)

    @Suppress("MagicNumber")
    val Success = Color(0xFF4EDEA3)
}
