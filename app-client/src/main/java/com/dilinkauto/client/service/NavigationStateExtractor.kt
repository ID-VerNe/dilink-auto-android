@file:Suppress("TooManyFunctions")

package com.dilinkauto.client.service

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.dilinkauto.client.FileLog
import com.dilinkauto.protocol.NavigationManeuver
import com.dilinkauto.protocol.NavigationState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 进程内导航状态总线：由 [NavigationNotificationListenerService] 写入，
 * [ConnectionService] 在双方协商 `FEATURE_NAVIGATION` 后订阅并节流上行。
 */
internal object NavigationStateBus {
    private val _state = MutableStateFlow<NavigationState?>(null)
    val state: StateFlow<NavigationState?> = _state.asStateFlow()

    fun publish(state: NavigationState?) {
        _state.value = state
    }
}

/**
 * 纯逻辑导航通知解析器：从主流导航应用的通知文本中提取转向、距离、道路名与 ETA。
 *
 * 仅处理白名单导航包名，其他应用通知一律返回 `null`；所有字段按协议 UTF-8 字节上限截断。
 */
internal object NavigationStateExtractor {

    const val PKG_AMAP = "com.autonavi.minimap"
    const val PKG_BAIDU_MAPS = "com.baidu.BaiduMap"
    const val PKG_TENCENT_MAP = "com.tencent.map"
    const val PKG_GOOGLE_MAPS = "com.google.android.apps.maps"

    val SUPPORTED_PACKAGES: Set<String> = setOf(
        PKG_AMAP,
        PKG_BAIDU_MAPS,
        PKG_TENCENT_MAP,
        PKG_GOOGLE_MAPS,
    )

    private val DISTANCE_REGEX = Regex(
        """(\d+(?:\.\d+)?\s*(?:公里|千米|米|km|m|mi|ft))""",
        RegexOption.IGNORE_CASE,
    )

    private val ETA_REGEX = Regex(
        """((?:剩余|约)?\s*\d+\s*(?:小时|分钟|min|hr|h)(?:\s*\d+\s*(?:分钟|min))?|\d{1,2}:\d{2}\s*(?:到达|ETA)?)""",
        RegexOption.IGNORE_CASE,
    )

    private val ROAD_PREFIXES = listOf("进入", "沿", "驶入", "onto ", "on ", "toward ", "towards ")

    fun isSupportedPackage(packageName: String): Boolean = packageName in SUPPORTED_PACKAGES

    @Suppress("LongParameterList", "ReturnCount")
    fun extract(
        packageName: String,
        title: String?,
        text: String?,
        subText: String? = null,
        bigText: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): NavigationState? {
        if (!isSupportedPackage(packageName)) return null
        val primaryRaw = title?.trim().orEmpty()
        val secondaryRaw = (bigText?.takeIf { it.isNotBlank() } ?: text)?.trim().orEmpty()
        val extraRaw = subText?.trim().orEmpty()
        val combined = listOf(primaryRaw, secondaryRaw, extraRaw)
            .filter { it.isNotEmpty() }
            .joinToString(" ")
        if (combined.isEmpty()) return null

        val distance = DISTANCE_REGEX.find(combined)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        val eta = extractEta(secondaryRaw, extraRaw)
        val maneuver = detectManeuver(combined)
        val roadName = extractRoadName(primaryRaw, secondaryRaw, distance, eta)
            .ifEmpty { primaryRaw }

        return NavigationState(
            isActive = true,
            maneuver = maneuver,
            distanceText = truncateUtf8(distance, NavigationState.MAX_TEXT_BYTES),
            roadName = truncateUtf8(roadName, NavigationState.MAX_TEXT_BYTES),
            etaText = truncateUtf8(eta, NavigationState.MAX_TEXT_BYTES),
            sourcePackage = packageName,
            timestampMs = nowMs.coerceAtLeast(0L),
        )
    }

    private fun truncateUtf8(value: String, maxBytes: Int): String {
        if (value.toByteArray(Charsets.UTF_8).size <= maxBytes) return value
        val sb = StringBuilder()
        var bytes = 0
        for (ch in value) {
            val charBytes = ch.toString().toByteArray(Charsets.UTF_8).size
            if (bytes + charBytes > maxBytes) break
            sb.append(ch)
            bytes += charBytes
        }
        return sb.toString()
    }

    private fun extractEta(secondary: String, subText: String): String {
        val fromSub = ETA_REGEX.find(subText)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        if (fromSub.isNotEmpty()) return fromSub
        return ETA_REGEX.find(secondary)?.groupValues?.getOrNull(1)?.trim().orEmpty()
    }

    private fun extractRoadName(
        primary: String,
        secondary: String,
        distance: String,
        eta: String,
    ): String {
        val fromPrefix = listOf(primary, secondary)
            .firstNotNullOfOrNull { findRoadAfterPrefix(it) }
        if (fromPrefix != null) return fromPrefix
        val fallback = secondary
            .replace(distance, "")
            .replace(eta, "")
            .trim(' ', '·', '|', '-', '，', ',')
        return if (fallback != primary) fallback else ""
    }

    private fun findRoadAfterPrefix(source: String): String? {
        for (prefix in ROAD_PREFIXES) {
            val idx = source.indexOf(prefix, ignoreCase = true)
            if (idx < 0) continue
            val candidate = source.substring(idx + prefix.length)
                .split("·", "|", "，", ",", "\n")
                .firstOrNull()
                ?.trim()
                .orEmpty()
            if (candidate.isNotEmpty()) return candidate
        }
        return null
    }

    @Suppress("CyclomaticComplexMethod")
    internal fun detectManeuver(text: String): NavigationManeuver {
        val lower = text.lowercase()
        return when {
            "到达" in text || "arrived" in lower || "destination" in lower -> NavigationManeuver.ARRIVE
            "掉头" in text || "调头" in text || "u-turn" in lower || "uturn" in lower -> NavigationManeuver.UTURN
            "环岛" in text || "roundabout" in lower -> NavigationManeuver.ROUNDABOUT
            "出口" in text || "exit" in lower -> NavigationManeuver.EXIT
            "并线" in text || "汇入" in text || "merge" in lower -> NavigationManeuver.MERGE
            "左前方" in text || "稍向左" in text || "slight left" in lower -> NavigationManeuver.SLIGHT_LEFT
            "右前方" in text || "稍向右" in text || "slight right" in lower -> NavigationManeuver.SLIGHT_RIGHT
            "左转" in text || "turn left" in lower || "left" in lower -> NavigationManeuver.TURN_LEFT
            "右转" in text || "turn right" in lower || "right" in lower -> NavigationManeuver.TURN_RIGHT
            "直行" in text || "straight" in lower || "continue" in lower -> NavigationManeuver.STRAIGHT
            else -> NavigationManeuver.UNKNOWN
        }
    }
}

/**
 * 导航帧节流器：启停状态切换立即放行，内容完全一致去重，常规更新按最小间隔限频。
 */
internal class NavigationStateThrottle(
    private val minIntervalMs: Long = DEFAULT_MIN_INTERVAL_MS,
) {
    private var lastSent: NavigationState? = null
    private var lastSentAtMs: Long = 0L

    fun shouldSend(state: NavigationState, nowMs: Long): Boolean {
        val prev = lastSent
        return when {
            prev == null -> true
            prev.isActive != state.isActive -> true
            isSameContent(prev, state) -> false
            else -> nowMs - lastSentAtMs >= minIntervalMs
        }
    }

    fun markSent(state: NavigationState, nowMs: Long) {
        lastSent = state
        lastSentAtMs = nowMs
    }

    fun reset() {
        lastSent = null
        lastSentAtMs = 0L
    }

    private fun isSameContent(a: NavigationState, b: NavigationState): Boolean =
        a.isActive == b.isActive &&
            a.maneuver == b.maneuver &&
            a.sourcePackage == b.sourcePackage &&
            a.roadName == b.roadName &&
            a.distanceText == b.distanceText &&
            a.etaText == b.etaText

    companion object {
        const val DEFAULT_MIN_INTERVAL_MS = 1_000L
    }
}

/**
 * 监听主流导航应用通知并把摘要发布到 [NavigationStateBus]。
 *
 * 未授予通知读取权限时系统不会绑定本服务，车机端无导航卡片、会话不受任何影响。
 */
class NavigationNotificationListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        try {
            val active = activeNotifications ?: return
            for (sbn in active) {
                if (handleNotificationPosted(sbn)) break
            }
        } catch (e: SecurityException) {
            FileLog.w(TAG, "Failed to scan active navigation notifications: ${e.message}")
        } catch (e: IllegalStateException) {
            FileLog.w(TAG, "Failed to scan active navigation notifications: ${e.message}")
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        handleNotificationPosted(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val pkg = sbn?.packageName ?: return
        val current = NavigationStateBus.state.value ?: return
        if (current.isActive && current.sourcePackage == pkg) {
            NavigationStateBus.publish(
                NavigationState.inactive(
                    sourcePackage = pkg,
                    timestampMs = System.currentTimeMillis(),
                ),
            )
        }
    }

    private fun handleNotificationPosted(sbn: StatusBarNotification): Boolean {
        val pkg = sbn.packageName?.takeIf { NavigationStateExtractor.isSupportedPackage(it) }
        val extras = if (pkg != null) sbn.notification?.extras else null
        val extracted = if (pkg != null && extras != null) {
            NavigationStateExtractor.extract(
                packageName = pkg,
                title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
                text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
                subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString(),
                bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
            )
        } else {
            null
        }
        if (extracted != null) {
            NavigationStateBus.publish(extracted)
        }
        return extracted != null
    }

    companion object {
        private const val TAG = "NavListener"
    }
}
