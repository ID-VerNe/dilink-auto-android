package com.dilinkauto.protocol

/**
 * Cross-module SharedPreferences contract.
 *
 * Holds the shared prefs file name and the keys that are read/written from
 * more than one file. A typo in a key string silently breaks the link
 * between writer and reader (e.g. IME restore reading a key that was never
 * written); collecting them here makes the contract explicit.
 *
 * Module-local keys that never cross a file boundary stay where they are.
 */
object AppPrefs {
    /** Shared prefs file name used by both the phone and car apps. */
    const val FILE_NAME = "dilinkauto"

    // Phone-side IME save/restore (ConnectionService writes, PhoneDisplayRestorer reads)
    const val SAVED_DEFAULT_IME = "saved_default_ime"

    // Phone-side log toggle (SettingsScreen toggles, FileLog + ConnectionService read)
    const val LOG_ENABLED = "log_enabled"
    const val LOG_ENABLED_USER_SET = "log_enabled_user_set"

    // 手机端「手动开始」的空闲退出等待分钟数（issue #306）。
    // SettingsScreen 写，ConnectionService 在每次监听循环读取；非法值由
    // IdleExitPolicy.sanitizeManualTimeoutMin 夹取。
    const val MANUAL_IDLE_TIMEOUT_MIN = "manual_idle_timeout_min"

    // 投屏时临时显示手机屏幕后是否自动重新遮罩（默认 true，WCAG 2.2 SC 2.2.1）。
    // SettingsScreen 写，ConnectionService 读。
    const val PHONE_SCREEN_AUTO_HIDE = "phone_screen_auto_hide"

    // 手机端自更新（issue #391）：设置页持久化偏好，默认开；属产品持久偏好，
    // 按 docs/FLAGS.md 归类不登记为临时开关。
    const val UPDATE_AUTO_CHECK = "update_auto_check"
    const val UPDATE_AUTO_DOWNLOAD = "update_auto_download"

    // 手机端握手发现车机版本落后时自动推送内嵌车机包（issue #392）。
    // 真开关，默认关（PIPE-FLAG-001），登记在 docs/FLAGS.md，真机证据后再转正。
    const val CAR_AUTO_UPDATE = "car_auto_update"

    // Car-side session/settings state (CarConnectionService reads+writes).
    // The desktop app mirrors these same key names in DesktopSettings for
    // config parity — keep both ends resolving to these constants.
    const val USER_DISCONNECTED = "user_disconnected"
    const val DEV_MODE = "dev_mode"
    const val STARTUP_DPI = "startup_dpi"
    const val STARTUP_FPS = "startup_fps"
    const val STARTUP_BITRATE = "startup_bitrate"
    const val DEV_PHONE_IP = "dev_phone_ip"

    // Car-side VD composite-area tier (issue #153 PB): 0 = AUTO, 1 = COMPAT_2560.
    // Read when building the handshake request, so a change applies on the next
    // connect / rotation re-handshake, never in the middle of a live VD.
    const val VD_AREA_TIER = "vd_area_tier"

    // Car-side audio mirroring toggle (issue #72, Refs #13). Written by the
    // settings switch, read when building the handshake request and by the S3
    // audio-channel gate. Default is ON (issue #13 decision 3).
    const val AUDIO_ENABLED = "audio_enabled"

    // Car-side text input bridge (issue #337): 默认 ON；关闭时不向手机宣告
    // FEATURE_TEXT_INPUT，也不显示车机输入条。
    const val TEXT_INPUT_ENABLED = "text_input_enabled"

    // 车机端昼夜主题模式：AUTO（跟随系统）/ LIGHT（浅色）/ DARK（深色），默认 AUTO。
    const val THEME_MODE = "theme_mode"

    // 车机端横屏导航栏位置：LEFT（左舵靠左）/ RIGHT（右舵靠右），默认 LEFT。
    const val DOCK_POSITION = "dock_position"
}
