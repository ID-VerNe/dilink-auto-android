package com.dilinkauto.client.service

import android.view.KeyEvent
import com.dilinkauto.protocol.MediaAction
import com.dilinkauto.protocol.ProtocolDecodeException

/**
 * 解码 `DataMsg.MEDIA_ACTION` 载荷为 [MediaAction]（纯 JVM 可测）。
 *
 * 空载荷或未知动作 ID 均抛出 [ProtocolDecodeException]，由调用方记录告警并安全丢弃。
 */
internal fun decodeMediaAction(payload: ByteArray): MediaAction {
    if (payload.isEmpty()) {
        throw ProtocolDecodeException("Empty MEDIA_ACTION payload")
    }
    return MediaAction.fromId(payload[0])
}

/**
 * 将协议层 [MediaAction] 映射为 Android 媒体键码（纯 JVM 可测）。
 *
 * `SEEK` 不对应单个硬件媒体键，返回 null 并由调用方安全忽略。
 */
internal fun mediaActionToKeyCode(action: MediaAction): Int? = when (action) {
    MediaAction.PLAY -> KeyEvent.KEYCODE_MEDIA_PLAY
    MediaAction.PAUSE -> KeyEvent.KEYCODE_MEDIA_PAUSE
    MediaAction.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
    MediaAction.PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
    MediaAction.SEEK -> null
}

/**
 * 处理车机发来的 `DataMsg.MEDIA_ACTION` 载荷：
 * 1. 使用 [MediaAction.fromId] 解码；坏载荷捕获 [ProtocolDecodeException] 并打告警；
 * 2. 映射为对应媒体键码后，按序派发成对的 [KeyEvent.ACTION_DOWN] 与 [KeyEvent.ACTION_UP]；
 * 3. 任何派发异常均隔离为告警，绝不中断数据通道读取线程。
 *
 * @return 成功派发按键事件返回 true，被拒绝或忽略返回 false。
 */
internal fun handleMediaActionPayload(
    payload: ByteArray,
    dispatchKeyEvent: (keyAction: Int, keyCode: Int) -> Unit,
    logWarn: (String) -> Unit,
): Boolean {
    val action = try {
        decodeMediaAction(payload)
    } catch (e: ProtocolDecodeException) {
        logWarn("Malformed MEDIA_ACTION ignored: ${e.message}")
        return false
    }
    val keyCode = mediaActionToKeyCode(action)
    if (keyCode == null) {
        logWarn("Unsupported MEDIA_ACTION ignored: $action")
        return false
    }
    return try {
        dispatchKeyEvent(KeyEvent.ACTION_DOWN, keyCode)
        dispatchKeyEvent(KeyEvent.ACTION_UP, keyCode)
        true
    } catch (e: Exception) {
        logWarn("MEDIA_ACTION dispatch failed for $action: ${e.message}")
        false
    }
}
