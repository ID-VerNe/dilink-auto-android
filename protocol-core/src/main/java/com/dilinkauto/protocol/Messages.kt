package com.dilinkauto.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Serializable protocol messages.
 * Uses simple binary encoding (no protobuf dependency for now — keeps APK small).
 * All multi-byte values are big-endian.
 */

/**
 * Thrown when a message payload is truncated or declares a length that exceeds the
 * remaining buffer. Replaces unchecked BufferUnderflowException so callers can catch
 * malformed frames uniformly without crashing the process.
 */
class ProtocolDecodeException(message: String) : Exception(message)

/**
 * Helpers for length-prefixed, bounds-checked decoding.
 * Every decoder reads a 2-byte unsigned length then [len] bytes; if the buffer does
 * not contain the declared bytes, [ProtocolDecodeException] is thrown instead of the
 * unchecked BufferUnderflowException (which previously escaped the reader coroutine
 * and crashed the app on a single malformed frame).
 */
private fun ByteBuffer.readShortLengthPrefixed(): String {
    if (remaining() < 2) throw ProtocolDecodeException("Truncated length prefix: need 2, have ${remaining()}")
    val len = getShort().toInt() and 0xFFFF
    if (len == 0) return ""
    if (remaining() < len) throw ProtocolDecodeException("Truncated string: need $len, have ${remaining()}")
    val bytes = ByteArray(len)
    get(bytes)
    return String(bytes, Charsets.UTF_8)
}

/**
 * Lenient variant of [readShortLengthPrefixed] for *optional trailing* string
 * fields: returns "" when the 2-byte length (or the declared bytes) are not
 * present instead of throwing. Older peers may omit these fields entirely —
 * strict parsing would turn that into a hard decode failure.
 * (Previously hand-written at each call site with slightly different bounds
 * checks; both sites now share this helper.)
 */
private fun ByteBuffer.readShortLengthPrefixedOrEmpty(): String {
    if (remaining() < 2) return ""
    val len = getShort().toInt() and 0xFFFF
    if (len == 0 || remaining() < len) return ""
    val bytes = ByteArray(len)
    get(bytes)
    return String(bytes, Charsets.UTF_8)
}

/** Read [len] bytes as a ByteArray, or throw [ProtocolDecodeException] if unavailable. */
private fun ByteBuffer.readBytes(len: Int): ByteArray {
    if (len == 0) return ByteArray(0)
    if (remaining() < len) throw ProtocolDecodeException("Truncated bytes: need $len, have ${remaining()}")
    val bytes = ByteArray(len)
    get(bytes)
    return bytes
}

private fun ByteBuffer.require(n: Int) {
    if (remaining() < n) throw ProtocolDecodeException("Need $n bytes, have ${remaining()}")
}

/**
 * Android package name / component shape check shared by the peers.
 *
 * Payloads that reach this validator end up interpolated into `am start` /
 * `pm uninstall` shell lines on the phone (shell UID), so the whitelist must
 * exclude every shell metacharacter — `;` `$` backtick quote whitespace `|`
 * `&` `>` `<` `(` `)` — not merely "looks like a package". A component is
 * `pkg/.Activity` (the class half may contain `$` for nested classes).
 *
 * Public (not internal) because the shell-quoting call sites live in other
 * modules — vd-server runs as shell UID and is exactly where these must hold.
 */
val PACKAGE_NAME_REGEX = Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)*$")
val COMPONENT_REGEX = Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)*/[A-Za-z0-9_.$]+$")

/** Throws [ProtocolDecodeException] unless [name] is a syntactically safe package name. */
fun requirePackageName(name: String): String {
    if (name.length > 255 || !PACKAGE_NAME_REGEX.matches(name)) {
        throw ProtocolDecodeException("Illegal package name: ${name.length} chars")
    }
    return name
}

/** Throws [ProtocolDecodeException] unless [component] is a syntactically safe component. */
fun requireComponentName(component: String): String {
    if (component.length > 512 || !COMPONENT_REGEX.matches(component)) {
        throw ProtocolDecodeException("Illegal component name")
    }
    return component
}

/**
 * Encode-side guard for 2-byte length prefixes: a UTF-8 payload >= 64KB used to
 * wrap negative through [java.nio.ByteBuffer.putShort] and desynchronise the
 * peer's parser. Fail loudly at the encoder instead.
 */
private fun encodeUtf8Field(value: String): ByteArray {
    val bytes = value.toByteArray(Charsets.UTF_8)
    require(bytes.size <= 0xFFFF) { "UTF-8 payload too long for a 16-bit prefix: ${bytes.size}" }
    return bytes
}

private fun ByteBuffer.putUtf8Bytes(bytes: ByteArray) {
    require(bytes.size <= 0xFFFF) { "UTF-8 payload too long for a 16-bit prefix: ${bytes.size}" }
    putShort(bytes.size.toShort())
    put(bytes)
}

// ─── Handshake ───

data class HandshakeRequest(
    val protocolVersion: Int = PROTOCOL_VERSION,
    val deviceName: String,
    val screenWidth: Int,
    val screenHeight: Int,
    /**
     * **接收端（车机 / 桌面端）想用、且能用的**能力位，默认只有视频。
     *
     * [FEATURE_AUDIO] 必须由「确实有音频解码器、且用户已打开音频开关」的
     * 调用方显式置位：S1 之前默认值是 `FEATURE_VIDEO or FEATURE_AUDIO`，
     * 导致车机握手与桌面端握手两个构造点都在「假广告」一个根本没人实现的
     * 9640 音频通道（issue #67，Refs #13）。手机不得从缺省位推断音频支持，
     * 它自己的能力走 [HandshakeResponse.supportedFeatures] 单独回传。
     */
    val supportedFeatures: Int = FEATURE_VIDEO,
    val displayMode: Byte = DISPLAY_MODE_VIRTUAL,
    val screenDpi: Int = 160,
    val appVersionCode: Int,
    val targetFps: Int = VideoConfig.TARGET_FPS,
    val appVersionName: String = "",
    /**
     * Car-side user override for the VD DPI. 0 = auto-calibrate via
     * [VideoConfig.calculateOptimalDpi] (the portrait-app-safe cap). Non-zero
     * in [120, 480] bypasses the cap and is used verbatim — fixes "UI too
     * small" for landscape apps at the cost of squeezing portrait-only apps.
     * Trailing field, so older peers that don't send it decode 0 (auto).
     */
    val dpiOverride: Int = 0,
    /**
     * Car-side requested video bitrate in bps (e.g. 2_000_000, 3_000_000, 4_000_000).
     * 0 = default (4 Mbps). Trailing field for backward compatibility.
     */
    val bitrate: Int = 0,
    /**
     * Car-side VD composite-area tier ([VdAreaTier]), issue #153 分节 PB.
     * `0` = [VdAreaTier.AUTO] (default), `1` = [VdAreaTier.COMPAT_2560].
     *
     * Session-scoped: the phone reads it once when building the VirtualDisplay.
     * It is **not** a runtime resize command. Trailing field — older phones
     * ignore the extra 4 bytes, and older cars that omit it decode as AUTO.
     */
    val vdAreaTier: Int = VdAreaTier.AUTO,
    /**
     * issue #276：车机握手时刻的单调时钟（`SystemClock.elapsedRealtime()`，毫秒）。
     *
     * 手机用它在收到握手的同一刻建立会话基准，把 CAR_LOG 行尾的 `[mono=N]`
     * 换算成「产生 → 落盘」的回传延迟。两端 `elapsedRealtime()` 各自从开机起算，
     * **直接相减不等于延迟**，必须先有这条基准。
     *
     * 尾字段：老车机不带这 8 字节时解出 `0`，手机据此不做换算；老手机只读自己
     * 认识的字段，会忽略多出来的尾字节。
     */
    val carMonoAtHandshakeMs: Long = 0,
    /**
     * issue #276：与 [carMonoAtHandshakeMs] 同一时刻的车机墙钟
     * （`System.currentTimeMillis()`）。
     *
     * 只用于把 CAR_LOG 行首的车机时间戳换算成手机侧可读时刻（对时差约等于
     * 握手单程，毫秒级）；**延迟一律用单调时钟算**，不拿两端墙钟相减。
     * 尾字段，缺省 `0`。
     */
    val carWallAtHandshakeMs: Long = 0,
) {
    fun encode(): ByteArray {
        val nameBytes = encodeUtf8Field(deviceName)
        val verNameBytes = encodeUtf8Field(appVersionName)
        val buf = ByteBuffer.allocate(4 + 2 + nameBytes.size + 4 + 4 + 4 + 1 + 4 + 4 + 4 + 2 + verNameBytes.size + 4 + 4 + 4 + 8 + 8)
            .order(ByteOrder.BIG_ENDIAN)
        buf.putInt(protocolVersion)
        buf.putUtf8Bytes(nameBytes)
        buf.putInt(screenWidth)
        buf.putInt(screenHeight)
        buf.putInt(supportedFeatures)
        buf.put(displayMode)
        buf.putInt(screenDpi)
        buf.putInt(appVersionCode)
        buf.putInt(targetFps)
        buf.putUtf8Bytes(verNameBytes)
        buf.putInt(dpiOverride)
        buf.putInt(bitrate)
        buf.putInt(vdAreaTier)
        buf.putLong(carMonoAtHandshakeMs)
        buf.putLong(carWallAtHandshakeMs)
        return buf.array()
    }

    companion object {
        fun decode(data: ByteArray): HandshakeRequest {
            val buf = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
            buf.require(4)
            val version = buf.getInt()
            val deviceName = buf.readShortLengthPrefixed()
            buf.require(12)
            val request = HandshakeRequest(
                protocolVersion = version,
                deviceName = deviceName,
                screenWidth = buf.getInt(),
                screenHeight = buf.getInt(),
                supportedFeatures = buf.getInt(),
                displayMode = if (buf.hasRemaining()) buf.get() else DISPLAY_MODE_VIRTUAL,
                screenDpi = if (buf.remaining() >= 4) buf.getInt() else 160,
                appVersionCode = if (buf.remaining() >= 4) buf.getInt() else 0,
                // Fallback for legacy peers that omit the field: this fork's
                // tuned target (24), not the generic 30.
                targetFps = if (buf.remaining() >= 4) buf.getInt() else VideoConfig.TARGET_FPS,
                appVersionName = if (buf.remaining() >= 2) buf.readShortLengthPrefixed() else "",
                dpiOverride = if (buf.remaining() >= 4) buf.getInt() else 0,
                bitrate = if (buf.remaining() >= 4) buf.getInt() else 0,
                vdAreaTier = if (buf.remaining() >= 4) buf.getInt() else VdAreaTier.AUTO,
                // issue #276：老车机没有这两条尾字段 → 0，手机不做跨端换算。
                carMonoAtHandshakeMs = if (buf.remaining() >= 8) buf.getLong() else 0,
                carWallAtHandshakeMs = if (buf.remaining() >= 8) buf.getLong() else 0,
            )
            return request
        }

        /**
         * Fluent builder for the two senders of a handshake (desktop and car).
         *
         * The wire format and its defaults already lived here; what drifted was
         * the *construction* of the message at each call site — the desktop and
         * the car each hand-rolled the same 8-field assembly with different
         * sources and, more importantly, different ownership of even-alignment
         * (docs/audit-srp-dry.md DRY-2).
         *
         * The builder does **not** align dimensions. Alignment direction is
         * sender-specific and load-bearing:
         *  - desktop floors to even and never goes below 2 ([DimAlign.evenMin2])
         *  - car widens its nav bar by one pixel so the viewport lands even
         *    ([DimAlign.offsetForEvenRemainder]) — the opposite direction
         *
         * Forcing one rule here would silently break the other, so each caller
         * keeps applying its own and the builder only removes field-name churn.
         */
        fun builder() = Builder()

        class Builder {
            private var deviceName: String = ""
            private var screenWidth: Int = 0
            private var screenHeight: Int = 0
            private var screenDpi: Int = 160
            private var appVersionCode: Int = 0
            private var supportedFeatures: Int = FEATURE_VIDEO
            private var targetFps: Int = VideoConfig.TARGET_FPS
            private var appVersionName: String = ""
            private var dpiOverride: Int = 0
            private var bitrate: Int = 0
            private var vdAreaTier: Int = VdAreaTier.AUTO
            private var carMonoAtHandshakeMs: Long = 0
            private var carWallAtHandshakeMs: Long = 0

            fun deviceName(value: String) = apply { deviceName = value }
            fun screenSize(width: Int, height: Int) = apply {
                screenWidth = width
                screenHeight = height
            }
            fun screenDpi(value: Int) = apply { screenDpi = value }
            fun appVersionCode(value: Int) = apply { appVersionCode = value }

            /** 显式开启：只有接收端确实能播放音频时才置 [FEATURE_AUDIO]。 */
            fun supportedFeatures(value: Int) = apply { supportedFeatures = value }
            fun targetFps(value: Int) = apply { targetFps = value }

            /** Car only; the desktop config has no version *name*. */
            fun appVersionName(value: String) = apply { appVersionName = value }
            fun dpiOverride(value: Int) = apply { dpiOverride = value }
            fun bitrate(value: Int) = apply { bitrate = value }

            /** Car-only VD area tier; the desktop keeps [VdAreaTier.AUTO] unless configured. */
            fun vdAreaTier(value: Int) = apply { vdAreaTier = value }

            /** issue #276：车机握手时刻的单调时钟与墙钟，缺省 0 = 不提供基准。 */
            fun clockAtHandshake(monoMs: Long, wallClockMs: Long) = apply {
                carMonoAtHandshakeMs = monoMs
                carWallAtHandshakeMs = wallClockMs
            }

            fun build() = HandshakeRequest(
                deviceName = deviceName,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                screenDpi = screenDpi,
                appVersionCode = appVersionCode,
                supportedFeatures = supportedFeatures,
                targetFps = targetFps,
                appVersionName = appVersionName,
                dpiOverride = dpiOverride,
                bitrate = bitrate,
                vdAreaTier = vdAreaTier,
                carMonoAtHandshakeMs = carMonoAtHandshakeMs,
                carWallAtHandshakeMs = carWallAtHandshakeMs,
            )
        }
    }
}

data class HandshakeResponse(
    val protocolVersion: Int = PROTOCOL_VERSION,
    val accepted: Boolean,
    val deviceName: String,
    val displayWidth: Int,
    val displayHeight: Int,
    val virtualDisplayId: Int = -1,
    val adbPort: Int = Ports.ADB_PORT,
    val vdServerJarPath: String = "",
    val connectionMethod: Byte = CONNECTION_METHOD_USB_ADB,
    val vdDpi: Int = VideoConfig.VIRTUAL_DISPLAY_DPI,
    /**
     * Phone-side recommended VirtualDisplay size (trailing fields, 0 = not
     * provided by older phones). This is [VdDimensions.compute]'s output: the
     * car viewport anti-crop scaled up to the phone's REAL physical long edge
     * so a Chinese-ROM IME, which hardcodes its width to the phone's physical
     * pixel width regardless of density, renders fully inside the VD.
     *
     * Deploy sites without shell access to the phone (the desktop ADB path)
     * MUST use these dims for the VirtualDisplay when > 0 — the desktop's own
     * viewport is the *encoder* size, not the VD size. Sizing the VD from the
     * viewport (1280x720) is what left the IME keyboard 1368px wide on a
     * 1280px canvas (chopped right edge, 2026-10-09). The phone's Shizuku
     * path already deployed with these values directly.
     */
    val vdWidth: Int = 0,
    val vdHeight: Int = 0,
    /**
     * **手机（采集端）实际能提供**的能力位。
     *
     * 与 [HandshakeRequest.supportedFeatures]（接收端想用什么）语义不同。
     * 只有两侧都置了 [FEATURE_AUDIO]，接收端才会去连 9640；音频开关的置灰
     * 依据是本字段，**不是**接收端自己的 `Build.VERSION.SDK_INT`：
     * Android 11（SDK 30）的音频采集下限只约束手机，不约束车机（车机
     * `minSdk` 为 26，见 issue #13 追评里的归属澄清）。
     *
     * 尾字段：老手机不带这 4 字节时解码为 0（不支持音频），这是安全的回退方向。
     */
    val supportedFeatures: Int = 0,
    /**
     * issue #21：手机端「允许上车」的包名集合（车机 App 列表白名单）。
     *
     * 车机端在**收到本响应的同一段代码里**就部署 vd-server（USB / TCP-ADB 路径，
     * 见 `app-server` 的 `VdServerDeployer`），远早于 `APP_LIST`
     * （后者要等 VD 生命周期连上、引擎已启动才发），所以白名单只能随握手响应
     * 下传：否则车机拼 argv 时手里没有任何集合，引擎日志是
     * `Allowlist: not handed down`，建屏恢复会把隐私应用（Shizuku 管理器、
     * 银行、相册…）拉到车机屏。
     *
     * 编码/解码复用 [VdDeployArgs.formatAllowedPackages] /
     * [VdDeployArgs.parseAllowedPackages]，与引擎 argv 的 `ALLOWED` 槽位同一套
     * 校验与哨兵（`-`）。尾字段：老手机不带这 2+N 字节时解码为空集合 =
     * 引擎不做白名单过滤（与引入该字段前一致）。
     */
    val allowedPackages: Set<String> = emptySet(),
    /**
     * 手机端打包的 `vd-server.jar` SHA-256 小写十六进制摘要（可选尾字段，向后兼容）。
     * 接收端（车机/桌面 ADB 部署器）启动 `app_process` 前必须在特权 shell 内核验此摘要，
     * 缺失或不匹配时 fail-closed 拒绝启动。
     */
    val vdServerJarSha256: String = "",
    /**
     * 本次会话用于 vd-server 9638/9639/9640 连接握手认证的高熵随机密钥（128-bit+ 十六进制）。
     * 仅在非空时作为可选尾字段编码，不破坏旧布局断言；绝不写入日志或 `/sdcard/`。
     */
    val sessionAuthToken: String = "",
    /**
     * 每次会话 256-bit 生命周期通道鉴权令牌（64 字符小写十六进制，32 字节）。
     *
     * 手机端在 `ConnectionService.handleHandshake` 生成并传给 `VirtualDisplayClient`；
     * ADB 部署路径（车机端 `VdServerDeployer` / 桌面端 `AdbDeployer`）通过本字段拿到
     * 令牌后经环境变量 [VdLifecycle.ENV_LIFECYCLE_TOKEN] 注入 `vd-server` 进程。
     * 尾字段：空字符串表示未携带（兼容旧对端与既有截断测试，编码时省略尾字节）。
     * 严禁将本字段写入日志或 `/sdcard/DiLinkAuto/`。
     */
    val lifecycleToken: String = "",
) {
    fun encode(): ByteArray {
        val nameBytes = encodeUtf8Field(deviceName)
        val jarPathBytes = encodeUtf8Field(vdServerJarPath)
        val allowedCsv = VdDeployArgs.formatAllowedPackages(allowedPackages)
        val allowedBytes = encodeUtf8Field(allowedCsv)
        val jarShaBytes = if (vdServerJarSha256.isNotEmpty()) {
            encodeUtf8Field(vdServerJarSha256)
        } else {
            ByteArray(0)
        }
        val authBytes = if (sessionAuthToken.isNotEmpty()) {
            encodeUtf8Field(sessionAuthToken)
        } else {
            ByteArray(0)
        }
        val normalizedLifecycleToken = VdLifecycle.decodeAuthTokenHex(lifecycleToken)
            ?.let { VdLifecycle.encodeAuthTokenHex(it) }
            .orEmpty()
        val lifecycleBytes = if (normalizedLifecycleToken.isNotEmpty()) {
            encodeUtf8Field(normalizedLifecycleToken)
        } else {
            ByteArray(0)
        }
        // 所有尾字段均为空时完全不写尾字节（保持旧布局与截断测试）；只要任一非空就按固定顺序
        // 写出占位空串，避免前序字段缺失导致后续字段错位。
        val tailExtra = when {
            lifecycleBytes.isNotEmpty() ->
                2 + jarShaBytes.size + 2 + authBytes.size + 2 + lifecycleBytes.size
            authBytes.isNotEmpty() -> 2 + jarShaBytes.size + 2 + authBytes.size
            jarShaBytes.isNotEmpty() -> 2 + jarShaBytes.size
            else -> 0
        }
        val buf = ByteBuffer.allocate(
            4 + 1 + 2 + nameBytes.size + 4 + 4 + 4 + 4 + 2 + jarPathBytes.size + 1 + 4 + 4 + 4 + 4 +
                2 + allowedBytes.size + tailExtra,
        ).order(ByteOrder.BIG_ENDIAN)
        buf.putInt(protocolVersion)
        buf.put(if (accepted) 1.toByte() else 0.toByte())
        buf.putUtf8Bytes(nameBytes)
        buf.putInt(displayWidth)
        buf.putInt(displayHeight)
        buf.putInt(virtualDisplayId)
        buf.putInt(adbPort)
        buf.putUtf8Bytes(jarPathBytes)
        buf.put(connectionMethod)
        buf.putInt(vdDpi)
        buf.putInt(vdWidth)
        buf.putInt(vdHeight)
        buf.putInt(supportedFeatures)
        buf.putUtf8Bytes(allowedBytes)
        if (tailExtra > 0) {
            buf.putUtf8Bytes(jarShaBytes)
            if (authBytes.isNotEmpty() || lifecycleBytes.isNotEmpty()) {
                buf.putUtf8Bytes(authBytes)
            }
            if (lifecycleBytes.isNotEmpty()) {
                buf.putUtf8Bytes(lifecycleBytes)
            }
        }
        return buf.array()
    }

    override fun toString(): String {
        val tokenState = if (lifecycleToken.isNotEmpty()) "<redacted>" else "<empty>"
        return "HandshakeResponse(protocolVersion=$protocolVersion, accepted=$accepted, " +
            "deviceName=$deviceName, displayWidth=$displayWidth, displayHeight=$displayHeight, " +
            "virtualDisplayId=$virtualDisplayId, adbPort=$adbPort, vdServerJarPath=$vdServerJarPath, " +
            "connectionMethod=$connectionMethod, vdDpi=$vdDpi, vdWidth=$vdWidth, vdHeight=$vdHeight, " +
            "supportedFeatures=$supportedFeatures, allowedPackages=$allowedPackages, " +
            "lifecycleToken=$tokenState)"
    }

    companion object {
        fun decode(data: ByteArray): HandshakeResponse {
            val buf = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
            buf.require(4 + 1)
            val version = buf.getInt()
            val accepted = buf.get() != 0.toByte()
            val deviceName = buf.readShortLengthPrefixed()
            buf.require(8)
            val dw = buf.getInt()
            val dh = buf.getInt()
            val vdId = if (buf.remaining() >= 4) buf.getInt() else -1
            val adbP = if (buf.remaining() >= 4) buf.getInt() else Ports.ADB_PORT
            val jarPath = buf.readShortLengthPrefixedOrEmpty() // optional trailing field
            val connMethod = if (buf.hasRemaining()) buf.get() else CONNECTION_METHOD_USB_ADB
            val vdDpi = if (buf.remaining() >= 4) buf.getInt() else VideoConfig.VIRTUAL_DISPLAY_DPI
            val vdW = if (buf.remaining() >= 4) buf.getInt() else 0
            val vdH = if (buf.remaining() >= 4) buf.getInt() else 0
            val features = if (buf.remaining() >= 4) buf.getInt() else 0
            // issue #21：`-` / 缺省 / 全部非法 → 空集合 = 不做白名单过滤。
            val allowed = VdDeployArgs.parseAllowedPackages(buf.readShortLengthPrefixedOrEmpty())
            val jarSha256 = buf.readShortLengthPrefixedOrEmpty()
            val authToken = buf.readShortLengthPrefixedOrEmpty()
            val rawLifecycleToken = buf.readShortLengthPrefixedOrEmpty()
            val lifecycleTokenValue = VdLifecycle.decodeAuthTokenHex(rawLifecycleToken)
                ?.let { VdLifecycle.encodeAuthTokenHex(it) }
                .orEmpty()
            return HandshakeResponse(
                protocolVersion = version,
                accepted = accepted,
                deviceName = deviceName,
                displayWidth = dw,
                displayHeight = dh,
                virtualDisplayId = vdId,
                adbPort = adbP,
                vdServerJarPath = jarPath,
                connectionMethod = connMethod,
                vdDpi = vdDpi,
                vdWidth = vdW,
                vdHeight = vdH,
                supportedFeatures = features,
                allowedPackages = allowed,
                vdServerJarSha256 = jarSha256,
                sessionAuthToken = authToken,
                lifecycleToken = lifecycleTokenValue,
            )
        }
    }
}

// ─── Touch Input ───

data class TouchEvent(
    val action: Byte, // TOUCH_DOWN, TOUCH_MOVE, TOUCH_UP, TOUCH_CANCEL
    val pointerId: Int,
    val x: Float, // Normalized 0.0-1.0 (relative to display)
    val y: Float, // Normalized 0.0-1.0
    val pressure: Float,
    val timestamp: Long,
) {
    fun encode(): ByteArray {
        val buf = ByteBuffer.allocate(25).order(ByteOrder.BIG_ENDIAN)
        buf.put(action)
        buf.putInt(pointerId)
        buf.putFloat(x)
        buf.putFloat(y)
        buf.putFloat(pressure)
        buf.putLong(timestamp)
        return buf.array()
    }

    companion object {
        fun decode(data: ByteArray): TouchEvent {
            val buf = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
            buf.require(1 + 4 + 4 + 4 + 4 + 8)
            return TouchEvent(
                action = buf.get(),
                pointerId = buf.getInt(),
                x = buf.getFloat(),
                y = buf.getFloat(),
                pressure = buf.getFloat(),
                timestamp = buf.getLong(),
            )
        }
    }
}

/** Batched MOVE: all pointers in a single message (reduces syscalls for multi-touch) */
data class TouchMoveBatch(val pointers: List<TouchEvent>) {
    fun encode(): ByteArray {
        val buf = ByteBuffer.allocate(1 + pointers.size * 24) // count + N * (id+x+y+p+ts)
            .order(ByteOrder.BIG_ENDIAN)
        buf.put(pointers.size.toByte())
        for (p in pointers) {
            buf.putInt(p.pointerId)
            buf.putFloat(p.x)
            buf.putFloat(p.y)
            buf.putFloat(p.pressure)
            buf.putLong(p.timestamp)
        }
        return buf.array()
    }

    companion object {
        fun decode(data: ByteArray): TouchMoveBatch {
            val buf = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
            buf.require(1)
            val count = buf.get().toInt() and 0xFF
            val pointers = (0 until count).map {
                buf.require(4 + 4 + 4 + 4 + 8)
                TouchEvent(
                    action = InputMsg.TOUCH_MOVE,
                    pointerId = buf.getInt(),
                    x = buf.getFloat(),
                    y = buf.getFloat(),
                    pressure = buf.getFloat(),
                    timestamp = buf.getLong(),
                )
            }
            return TouchMoveBatch(pointers)
        }
    }
}

// ─── App List ───

data class AppInfo(
    val packageName: String,
    val appName: String,
    val category: AppCategory,
    val iconPng: ByteArray = ByteArray(0),
    val iconHash: String = "",
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AppInfo) return false
        return packageName == other.packageName
    }

    override fun hashCode(): Int = packageName.hashCode()
}

enum class AppCategory(val id: Byte) {
    NAVIGATION(0),
    MUSIC(1),
    COMMUNICATION(2),
    OTHER(3),
    ;

    companion object {
        /**
         * Unknown ids are corruption, not "OTHER": silently coercing hides a
         * malformed frame and desynchronises the rest of the parse.
         */
        fun fromId(id: Byte): AppCategory = entries.find { it.id == id }
            ?: throw ProtocolDecodeException("Unknown AppCategory id: $id")
    }
}

data class AppListMessage(val apps: List<AppInfo>) {
    fun encode(): ByteArray {
        val count = apps.size
        require(count <= 0xFFFF) { "AppList count too large for a 16-bit prefix: $count" }
        val pkgBytesList = arrayOfNulls<ByteArray>(count)
        val nameBytesList = arrayOfNulls<ByteArray>(count)
        val hashBytesList = arrayOfNulls<ByteArray>(count)
        var totalSize = 2L
        for (i in 0 until count) {
            val app = apps[i]
            val pkgBytes = encodeUtf8Field(app.packageName)
            val nameBytes = encodeUtf8Field(app.appName)
            val hashBytes = encodeUtf8Field(app.iconHash)
            pkgBytesList[i] = pkgBytes
            nameBytesList[i] = nameBytes
            hashBytesList[i] = hashBytes
            totalSize += 2 + pkgBytes.size + 2 + nameBytes.size + 1 + 4 +
                app.iconPng.size.toLong() + 2 + hashBytes.size
        }
        require(totalSize <= Int.MAX_VALUE) { "AppList payload too large: $totalSize bytes" }
        val buf = ByteBuffer.allocate(totalSize.toInt()).order(ByteOrder.BIG_ENDIAN)
        buf.putShort(count.toShort())
        for (i in 0 until count) {
            val app = apps[i]
            buf.putUtf8Bytes(pkgBytesList[i]!!)
            buf.putUtf8Bytes(nameBytesList[i]!!)
            buf.put(app.category.id)
            buf.putInt(app.iconPng.size)
            buf.put(app.iconPng)
            buf.putUtf8Bytes(hashBytesList[i]!!)
        }
        return buf.array()
    }

    companion object {
        fun decode(data: ByteArray): AppListMessage {
            val buf = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
            buf.require(2)
            val count = buf.getShort().toInt() and 0xFFFF
            val apps = (0 until count).map {
                val pkg = requirePackageName(buf.readShortLengthPrefixed())
                val name = buf.readShortLengthPrefixed()
                buf.require(1)
                val category = AppCategory.fromId(buf.get())
                buf.require(4)
                val iconSize = buf.getInt()
                if (iconSize < 0 || iconSize > AppIconLimits.MAX_ICON_BYTES) {
                    throw ProtocolDecodeException("Invalid icon size: $iconSize (max ${AppIconLimits.MAX_ICON_BYTES})")
                }
                // Truncated icon must fail the decode: silently dropping it made
                // the next readShortLengthPrefixedOrEmpty() consume icon bytes as
                // the hash length, caching a garbage iconHash under a real key.
                val iconPng = if (iconSize > 0) buf.readBytes(iconSize) else ByteArray(0)
                val iconHash = buf.readShortLengthPrefixedOrEmpty() // optional trailing field
                AppInfo(
                    packageName = pkg,
                    appName = name,
                    category = category,
                    iconPng = iconPng,
                    iconHash = iconHash,
                )
            }
            return AppListMessage(apps)
        }
    }
}

// ─── Media ───

data class MediaMetadata(
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
) {
    fun encode(): ByteArray {
        val titleBytes = encodeUtf8Field(title)
        val artistBytes = encodeUtf8Field(artist)
        val albumBytes = encodeUtf8Field(album)
        val totalSize = 2 + titleBytes.size + 2 + artistBytes.size + 2 + albumBytes.size + 8
        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.BIG_ENDIAN)
        buf.putUtf8Bytes(titleBytes)
        buf.putUtf8Bytes(artistBytes)
        buf.putUtf8Bytes(albumBytes)
        buf.putLong(durationMs)
        return buf.array()
    }

    companion object {
        fun decode(data: ByteArray): MediaMetadata {
            val buf = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
            val title = buf.readShortLengthPrefixed()
            val artist = buf.readShortLengthPrefixed()
            val album = buf.readShortLengthPrefixed()
            buf.require(8)
            return MediaMetadata(
                title = title,
                artist = artist,
                album = album,
                durationMs = buf.getLong(),
            )
        }
    }
}

data class PlaybackState(
    val state: Byte, // 0=stopped, 1=playing, 2=paused
    val positionMs: Long,
) {
    fun encode(): ByteArray = ByteBuffer.allocate(9).order(ByteOrder.BIG_ENDIAN)
        .put(state)
        .putLong(positionMs)
        .array()

    companion object {
        const val STOPPED: Byte = 0
        const val PLAYING: Byte = 1
        const val PAUSED: Byte = 2

        fun decode(data: ByteArray): PlaybackState {
            val buf = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
            buf.require(1 + 8)
            return PlaybackState(buf.get(), buf.getLong())
        }
    }
}

// ─── Media Actions (car → phone) ───

enum class MediaAction(val id: Byte) {
    PLAY(0),
    PAUSE(1),
    NEXT(2),
    PREVIOUS(3),
    SEEK(4),
    ;

    companion object {
        /** Unknown ids are corruption — the old `?: PLAY` started playback on a typo. */
        fun fromId(id: Byte): MediaAction = entries.find { it.id == id }
            ?: throw ProtocolDecodeException("Unknown MediaAction id: $id")
    }
}

/**
 * 车机 → 手机的媒体控制命令载荷（[DataMsg.MEDIA_ACTION]）。
 *
 * 线格式：
 * - 非 SEEK 命令（PLAY / PAUSE / NEXT / PREVIOUS）：1 字节 `[action.id]`；
 * - [MediaAction.SEEK]：9 字节 `[action.id (1B)] + [positionMs (int64, big-endian, 8B)]`。
 */
data class MediaActionMessage(
    val action: MediaAction,
    val positionMs: Long? = null,
) {
    init {
        if (action == MediaAction.SEEK) {
            val pos = positionMs
                ?: throw IllegalArgumentException("MediaAction.SEEK requires non-null positionMs")
            if (pos < 0L) {
                throw IllegalArgumentException("MediaAction.SEEK positionMs must be >= 0, got $pos")
            }
        } else if (positionMs != null) {
            throw IllegalArgumentException("positionMs is only valid for MediaAction.SEEK, got $action")
        }
    }

    fun encode(): ByteArray = if (action == MediaAction.SEEK) {
        ByteBuffer.allocate(1 + 8).order(ByteOrder.BIG_ENDIAN)
            .put(action.id)
            .putLong(positionMs!!)
            .array()
    } else {
        byteArrayOf(action.id)
    }

    companion object {
        fun decode(data: ByteArray): MediaActionMessage {
            val buf = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
            buf.require(1)
            val action = MediaAction.fromId(buf.get())
            return if (action == MediaAction.SEEK) {
                if (buf.remaining() != 8) {
                    throw ProtocolDecodeException(
                        "MediaAction.SEEK payload must be 9 bytes (1B action + 8B positionMs), got ${data.size}",
                    )
                }
                val positionMs = buf.getLong()
                if (positionMs < 0L) {
                    throw ProtocolDecodeException("MediaAction.SEEK positionMs must be >= 0, got $positionMs")
                }
                MediaActionMessage(action = MediaAction.SEEK, positionMs = positionMs)
            } else {
                if (buf.remaining() != 0) {
                    throw ProtocolDecodeException(
                        "MediaAction.$action payload must be 1 byte, got ${data.size}",
                    )
                }
                MediaActionMessage(action = action)
            }
        }
    }
}

// ─── Launch App (car → phone) ───

data class LaunchAppMessage(val packageName: String) {
    fun encode(): ByteArray = packageName.toByteArray(Charsets.UTF_8)

    companion object {
        /**
         * The payload is interpolated into `am start` / `pm uninstall` shell
         * lines running as shell UID on the phone, so it is validated at the
         * decoder boundary — the shell-quoting at the call sites is defence in
         * depth, not the only gate.
         */
        fun decode(data: ByteArray): LaunchAppMessage =
            LaunchAppMessage(requirePackageName(String(data, Charsets.UTF_8)))
    }
}

// ─── App Actions ───

/** Phone → Car: an app was uninstalled (payload in DataMsg.APP_UNINSTALLED) */
data class AppUninstalledMessage(val packageName: String) {
    fun encode(): ByteArray = packageName.toByteArray(Charsets.UTF_8)

    companion object {
        fun decode(data: ByteArray): AppUninstalledMessage =
            AppUninstalledMessage(requirePackageName(String(data, Charsets.UTF_8)))
    }
}

// ─── Phone status (issue #151) ───

/**
 * 手机电量 / 充电状态（issue #151，载荷在 [DataMsg.PHONE_STATUS]）。
 *
 * 定长 3 字节，全部无符号读取：
 *
 * ```
 * +-------------+--------+-----------------------------------------------+
 * | level       | uint8  | 0-100，手机端已按 EXTRA_LEVEL/EXTRA_SCALE 换算   |
 * | flags       | uint8  | bit0 = 充电中；其余位保留，解码头忽略            |
 * | temperature | int8   | 摄氏度；超出 -40..100（含 -128）= 手机未上报       |
 * +-------------+--------+-----------------------------------------------+
 * ```
 *
 * 为什么定长且**多余字节也判错**：这是个纯状态向量，长度由协议钉死。多出来
 * 的字节只可能来自对端组帧错位（或未来版本硬塞尾字段），静默按前 3 字节解析
 * 会把错位当成合法数据渲染出去；按 [ProtocolDecodeException] 显式拒绝，车机
 * 端的 `handleDataFrame` 会记一条警告并继续跑，不会打断整条会话。
 *
 * 温度只是顺带携带（手机 `EXTRA_TEMPERATURE` 的 0.1°C 换算成整数），v1 不上屏。
 */
data class PhoneStatus(
    val level: Int,
    val charging: Boolean,
    val temperatureC: Int? = null,
) {
    fun encode(): ByteArray {
        require(level in 0..100) { "Battery level out of range 0-100: $level" }
        val temp = temperatureC
        require(temp == null || (temp in MIN_TEMPERATURE_C..MAX_TEMPERATURE_C)) {
            "Battery temperature out of range $MIN_TEMPERATURE_C..$MAX_TEMPERATURE_C: $temp"
        }
        return ByteArray(PAYLOAD_SIZE).also { out ->
            out[0] = level.toByte()
            out[1] = (if (charging) FLAG_CHARGING else 0).toByte()
            out[2] = (temp ?: TEMPERATURE_UNKNOWN).toByte()
        }
    }

    companion object {
        /** 定长载荷字节数：level + flags + temperature。 */
        const val PAYLOAD_SIZE = 3

        /** flags 的 bit0：正在充电（`EXTRA_STATUS` 为 CHARGING / FULL）。 */
        const val FLAG_CHARGING = 0x01

        /** 手机未上报温度时的哨兵值（有符号 int8）。 */
        const val TEMPERATURE_UNKNOWN = -128

        /** 手机电池的合理温度区间：低于 -40°C 或高于 100°C 一定是坏数据。 */
        const val MIN_TEMPERATURE_C = -40
        const val MAX_TEMPERATURE_C = 100

        fun decode(data: ByteArray): PhoneStatus {
            if (data.size != PAYLOAD_SIZE) {
                throw ProtocolDecodeException(
                    "PhoneStatus payload must be $PAYLOAD_SIZE bytes, got ${data.size}",
                )
            }
            val level = data[0].toInt() and 0xFF
            if (level > 100) {
                throw ProtocolDecodeException("PhoneStatus level out of range 0-100: $level")
            }
            val flags = data[1].toInt() and 0xFF
            val rawTemp = data[2].toInt() // Byte 有符号扩展，-128 即哨兵
            // issue #245-D：encode 只允许 -40..100，decode 必须对称。int8 的其余取值
            // （含哨兵 -128）一律按「手机未上报」处理，不能把坏数据原样透传给车机。
            val temperatureC = rawTemp.takeIf { it in MIN_TEMPERATURE_C..MAX_TEMPERATURE_C }
            return PhoneStatus(
                level = level,
                charging = flags and FLAG_CHARGING != 0,
                temperatureC = temperatureC,
            )
        }
    }
}

/** Phone → Car: app info data for display on car screen (payload in DataMsg.APP_INFO_DATA) */
data class AppInfoDataMessage(
    val packageName: String,
    val appName: String,
    val versionName: String,
    val versionCode: Long,
    val installTime: Long,
    val targetSdk: Int,
) {
    fun encode(): ByteArray {
        val pkgBytes = encodeUtf8Field(packageName)
        val nameBytes = encodeUtf8Field(appName)
        val verBytes = encodeUtf8Field(versionName)
        val buf = ByteBuffer.allocate(
            2 + pkgBytes.size + 2 + nameBytes.size + 2 + verBytes.size + 8 + 8 + 4,
        ).order(ByteOrder.BIG_ENDIAN)
        buf.putUtf8Bytes(pkgBytes)
        buf.putUtf8Bytes(nameBytes)
        buf.putUtf8Bytes(verBytes)
        buf.putLong(versionCode)
        buf.putLong(installTime)
        buf.putInt(targetSdk)
        return buf.array()
    }

    companion object {
        fun decode(data: ByteArray): AppInfoDataMessage {
            val buf = ByteBuffer.wrap(data)
            val packageName = buf.readShortLengthPrefixed()
            val appName = buf.readShortLengthPrefixed()
            val versionName = buf.readShortLengthPrefixed()
            buf.require(8 + 8 + 4)
            return AppInfoDataMessage(
                packageName = packageName,
                appName = appName,
                versionName = versionName,
                versionCode = buf.long,
                installTime = buf.long,
                targetSdk = buf.int,
            )
        }
    }
}

// ─── Live Display Scaling (car → phone/vd-server) ───

/**
 * 车机实时显示缩放命令中的窗口形态枚举（[ControlMsg.SET_LIVE_DISPLAY_SCALING]）。
 */
enum class DisplayWindowMode(val id: Byte) {
    /** 保持当前窗口形态不变（仅调整 DPI 时使用）。 */
    UNCHANGED(0),

    /** 将前台应用铺满虚拟屏全屏边界（`0 0 W H`）。 */
    FULLSCREEN(1),

    /** 将前台应用调整为居中竖屏窗口边界，并在会话内记住该包名。 */
    ADAPTIVE_PORTRAIT(2),
    ;

    companion object {
        fun fromId(id: Byte): DisplayWindowMode = entries.find { it.id == id }
            ?: throw ProtocolDecodeException("Unknown DisplayWindowMode id: $id")
    }
}

/**
 * 车机 → 手机（vd-server）实时显示缩放载荷（[ControlMsg.SET_LIVE_DISPLAY_SCALING]）。
 *
 * 线格式（大端序）：
 * - `dpi` (int32, 4B)：`-1` 表示不修改 DPI，`0` 表示恢复自动（`wm density reset`），`120..480` 表示目标 DPI；
 * - `windowMode` (uint8, 1B)：见 [DisplayWindowMode]；
 * - `packageName` (2B len + UTF-8)：可选目标前台应用包名，非空时经 [requirePackageName] 校验。
 */
data class LiveDisplayScalingMessage(
    val dpi: Int = DPI_UNCHANGED,
    val windowMode: DisplayWindowMode = DisplayWindowMode.UNCHANGED,
    val packageName: String = "",
) {
    init {
        require(dpi == DPI_UNCHANGED || dpi == DPI_AUTO || dpi in MIN_DPI..MAX_DPI) {
            "Live display DPI must be $DPI_UNCHANGED, $DPI_AUTO, or in $MIN_DPI..$MAX_DPI, got $dpi"
        }
        if (packageName.isNotEmpty()) {
            requirePackageName(packageName)
        }
    }

    fun encode(): ByteArray {
        val pkgBytes = encodeUtf8Field(packageName)
        val buf = ByteBuffer.allocate(HEADER_BYTES + LENGTH_PREFIX_BYTES + pkgBytes.size)
            .order(ByteOrder.BIG_ENDIAN)
        buf.putInt(dpi)
        buf.put(windowMode.id)
        buf.putUtf8Bytes(pkgBytes)
        return buf.array()
    }

    companion object {
        /** DPI(4B) + windowMode(1B) 固定头长度。 */
        private const val HEADER_BYTES = 5

        /** UTF-8 长度前缀字节数。 */
        private const val LENGTH_PREFIX_BYTES = 2

        /** 不修改当前虚拟屏 DPI。 */
        const val DPI_UNCHANGED = -1

        /** 恢复自动计算 DPI（`wm density reset -d <id>`）。 */
        const val DPI_AUTO = 0

        /** 实时 DPI 允许的最小值。 */
        const val MIN_DPI = 120

        /** 实时 DPI 允许的最大值。 */
        const val MAX_DPI = 480

        fun decode(data: ByteArray): LiveDisplayScalingMessage {
            val buf = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
            buf.require(HEADER_BYTES)
            val dpi = buf.getInt()
            if (dpi != DPI_UNCHANGED && dpi != DPI_AUTO && dpi !in MIN_DPI..MAX_DPI) {
                throw ProtocolDecodeException("Invalid live display DPI: $dpi")
            }
            val mode = DisplayWindowMode.fromId(buf.get())
            val rawPkg = buf.readShortLengthPrefixedOrEmpty()
            val safePkg = if (rawPkg.isNotEmpty()) requirePackageName(rawPkg) else ""
            return LiveDisplayScalingMessage(
                dpi = dpi,
                windowMode = mode,
                packageName = safePkg,
            )
        }
    }
}

// ─── Phone-Synced Launcher Config (phone → car) ───

/**
 * 手机 → 车机的启动器顺序与默认启动应用配置（[DataMsg.LAUNCHER_CONFIG]）。
 *
 * 线格式（大端序）：
 * - `count` (uint16, 2B)：有序应用包名数量；
 * - `orderedPackages` (`count` × `[2B len + UTF-8]`)：按手机端自定义顺序排列的包名列表；
 * - `defaultStartupPackage` (`2B len + UTF-8`)：默认启动应用包名，空串表示不自动启动。
 *
 * 所有非空包名均在编解码边界强制经 [requirePackageName] 校验。
 */
data class LauncherConfigMessage(
    val orderedPackages: List<String>,
    val defaultStartupPackage: String? = null,
) {
    init {
        require(orderedPackages.size <= MAX_ORDERED_PACKAGES) {
            "LauncherConfig orderedPackages too large: ${orderedPackages.size}"
        }
        for (pkg in orderedPackages) {
            requirePackageName(pkg)
        }
        if (defaultStartupPackage != null) {
            requirePackageName(defaultStartupPackage)
        }
    }

    fun encode(): ByteArray {
        val pkgBytesList = orderedPackages.map { encodeUtf8Field(it) }
        val startupBytes = encodeUtf8Field(defaultStartupPackage.orEmpty())
        var totalSize = 2 + 2 + startupBytes.size
        for (bytes in pkgBytesList) {
            totalSize += 2 + bytes.size
        }
        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.BIG_ENDIAN)
        buf.putShort(pkgBytesList.size.toShort())
        for (bytes in pkgBytesList) {
            buf.putUtf8Bytes(bytes)
        }
        buf.putUtf8Bytes(startupBytes)
        return buf.array()
    }

    companion object {
        /** 16 位无符号计数上限。 */
        const val MAX_ORDERED_PACKAGES = 0xFFFF

        fun decode(data: ByteArray): LauncherConfigMessage {
            val buf = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
            buf.require(2)
            val count = buf.getShort().toInt() and MAX_ORDERED_PACKAGES
            val seen = LinkedHashSet<String>(count)
            repeat(count) {
                val pkg = requirePackageName(buf.readShortLengthPrefixed())
                seen.add(pkg)
            }
            val rawStartup = buf.readShortLengthPrefixedOrEmpty()
            val startupPkg = if (rawStartup.isNotEmpty()) requirePackageName(rawStartup) else null
            return LauncherConfigMessage(
                orderedPackages = seen.toList(),
                defaultStartupPackage = startupPkg,
            )
        }
    }
}
