package com.dilinkauto.client.display

import com.dilinkauto.client.FileLog
import com.dilinkauto.protocol.FrameCodec
import com.dilinkauto.protocol.NioReader
import com.dilinkauto.protocol.TextInput
import com.dilinkauto.protocol.VdLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.AsynchronousCloseException
import java.nio.channels.ClosedChannelException
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.util.concurrent.Callable
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/**
 * Lifecycle channel to the VD server process running as shell UID.
 *
 * Receives display-ready and stack-empty notifications from the VD server over
 * localhost. Sends CMD_STOP to the VD server.
 *
 * Video and touch flow directly between VD server and car (ports 9638/9639).
 * This class handles only the lifecycle/command channel on localhost:19647.
 */
class VirtualDisplayClient(
    private val scope: CoroutineScope,
    private val appContext: android.content.Context,
    expectedAuthToken: ByteArray = VdLifecycle.generateAuthToken(),
    private val candidateHandshakeTimeoutMs: Long = DEFAULT_CANDIDATE_HANDSHAKE_TIMEOUT_MS,
) {
    private var log: RelayLog = fileRelayLog

    internal constructor(
        scope: CoroutineScope,
        appContext: android.content.Context,
        expectedAuthToken: ByteArray,
        candidateHandshakeTimeoutMs: Long,
        log: RelayLog,
    ) : this(scope, appContext, expectedAuthToken, candidateHandshakeTimeoutMs) {
        this.log = log
    }

    private val expectedAuthToken: ByteArray = expectedAuthToken.copyOf().also {
        require(it.size == VdLifecycle.AUTH_TOKEN_BYTES) {
            "expectedAuthToken must be ${VdLifecycle.AUTH_TOKEN_BYTES} bytes, got ${it.size}"
        }
    }

    internal val expectedAuthTokenHex: String
        get() = VdLifecycle.encodeAuthTokenHex(expectedAuthToken)

    @Volatile private var channel: SocketChannel? = null

    @Volatile private var reader: NioReader? = null
    private val writeBuf = ByteBuffer.allocate(64)
    private val writeLock = Any()

    @Volatile
    var displayId: Int = -1
    var hasDirectInjection: Boolean = false
        private set

    @Volatile
    var isConnected = false
        private set

    @Volatile private var serverChannel: ServerSocketChannel? = null
    private var commandRelayJob: Job? = null

    // Callbacks for relaying VD signals to ConnectionService
    var onStackEmpty: (() -> Unit)? = null
    var onDisplayReady: (() -> Unit)? = null

    /**
     * issue #338：vd-server 下发的手机屏显示/隐藏指令。`true` = 显示手机屏幕（撤罩），
     * `false` = 隐藏手机屏幕（黑屏遮罩）。回调在 IO relay 线程执行。
     */
    var onDisplayPower: ((Boolean) -> Unit)? = null

    /**
     * 安全加固：vd-server 转发的应用卸载请求（已校验白名单）。回调在 IO relay 线程执行，
     * 由 ConnectionService 切到主线程调起系统卸载确认框。
     */
    var onAppUninstallRequest: ((String) -> Unit)? = null

    /**
     * issue #527：vd-server 上报的 VD 前台应用变化（[VdLifecycle.MSG_APP_FOREGROUND]）。
     * `null` = 当前无前台应用（VD home / 空栈）。回调在 IO relay 线程执行，由
     * ConnectionService 原样经 `ControlMsg.APP_STARTED` 回传车机。
     */
    var onForegroundApp: ((String?) -> Unit)? = null

    /**
     * issue #337：19647 文本中继回调。返回 true 表示文本已交给手机端无 UI IME
     * （焦点就绪并成功 commit/delete/action），false 表示失败（无焦点/无 IME 服务）。
     * 回调在 IO relay 线程执行；调用方负责把 Boolean 转成 TEXT_INPUT_STATE 回传车机。
     */
    var onTextCommit: ((String) -> Boolean)? = null
    var onTextDelete: ((Int) -> Boolean)? = null
    var onTextEditorAction: ((Int) -> Boolean)? = null

    /** 每次文本操作回调的结果（true/false），由 ConnectionService 上行给车机（1/2）。 */
    var onTextOperationResult: ((Boolean) -> Unit)? = null

    /** vd-server 汇报的无 UI IME 切换状态（0/1/2）。 */
    var onTextImeState: ((Int) -> Unit)? = null

    /**
     * Opens the ServerSocket immediately (synchronous, instant).
     * Call this BEFORE deploying the VD server so the socket is ready
     * when the VD server connects back.
     *
     * Bound to loopback, not 0.0.0.0: the channel is documented as
     * localhost-only (the VD server reverse-connects from the phone itself),
     * and the first message read after accept (`MSG_DISPLAY_READY`) carries the
     * displayId that touch is injected into — a LAN peer winning the accept race
     * could redirect that (audit A-M10).
     */
    fun startListening(port: Int = SERVER_PORT) {
        try {
            serverChannel?.close()
        } catch (_: Exception) {}
        val ch = ServerSocketChannel.open()
        ch.configureBlocking(false)
        ch.socket().reuseAddress = true
        ch.socket().bind(InetSocketAddress("127.0.0.1", port))
        serverChannel = ch
        val actualPort = ch.socket().localPort
        log.info("Listening for VD server lifecycle on 127.0.0.1:$actualPort")
    }

    /** 返回当前已绑定的本地监听端口（未监听返回 -1），便于单测绑定临时端口 0。 */
    internal fun boundPort(): Int = serverChannel?.socket()?.localPort ?: -1

    /**
     * Waits for the VD server to connect on the already-open ServerSocket.
     * Call startListening() first.
     *
     * 每个接入的回环候选连接必须在短超时（[candidateHandshakeTimeoutMs]）内先发送
     * `MSG_AUTH` + 32 字节会话令牌并通过常量时间校验，随后发送 `MSG_DISPLAY_READY`。
     * 鉴权失败、协议不符或超时的候选连接只关闭该候选 socket 并记 W 级日志，
     * accept 循环继续等待真正的 `vd-server`，直至总超时 [timeoutMs] 到期。
     */
    suspend fun acceptConnection(port: Int = SERVER_PORT, timeoutMs: Int = 60000): Boolean {
        return withContext(Dispatchers.IO) {
            var ch = serverChannel
            if (ch == null || !ch.isOpen) {
                startListening(port)
                ch = serverChannel
            }
            if (ch == null || !ch.isOpen) {
                log.error("acceptConnection: Failed to open ServerSocket on port $port", IOException("ServerSocket not open"))
                return@withContext false
            }
            try {
                log.info("Waiting for VD server lifecycle connection...")

                val deadline = System.currentTimeMillis() + timeoutMs
                while (isActive && System.currentTimeMillis() < deadline) {
                    val candidate = ch.accept()
                    if (candidate == null) {
                        delay(50)
                        continue
                    }

                    // 仅允许回环地址接入，非回环连接拒绝并继续等待。
                    val remote = candidate.remoteAddress
                    val isLoopback = remote is InetSocketAddress && remote.address.isLoopbackAddress
                    if (!isLoopback) {
                        log.warn("Refused non-loopback lifecycle connection from $remote")
                        try {
                            candidate.close()
                        } catch (_: Exception) {}
                        continue
                    }

                    val remainingMs = (deadline - System.currentTimeMillis()).coerceAtLeast(1L)
                    val handshakeTimeoutMs = minOf(candidateHandshakeTimeoutMs, remainingMs)
                    val authenticated = tryAuthenticateCandidate(candidate, remote, handshakeTimeoutMs)
                    if (authenticated != null) {
                        channel = authenticated.channel
                        reader = authenticated.reader
                        displayId = authenticated.displayId
                        hasDirectInjection = authenticated.hasDirectInjection
                        isConnected = true
                        log.info("VD server connected (authenticated), displayId=$displayId directInjection=$hasDirectInjection")
                        onDisplayReady?.invoke()
                        startCommandRelay()
                        return@withContext true
                    }
                }

                log.warn("VD server did not connect within ${timeoutMs}ms")
                false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.error("VD accept failed: ${e.message}", e)
                false
            } finally {
                try {
                    serverChannel?.close()
                } catch (_: Exception) {}
                serverChannel = null
            }
        }
    }

    private data class AuthenticatedCandidate(
        val channel: SocketChannel,
        val reader: NioReader,
        val displayId: Int,
        val hasDirectInjection: Boolean,
    )

    /**
     * 对单个回环候选连接执行带短超时的首帧鉴权 + `MSG_DISPLAY_READY` 握手。
     * 校验失败或超时时关闭候选 reader 与 socket 并返回 null（绝不打印令牌明文）。
     */
    private suspend fun tryAuthenticateCandidate(
        candidate: SocketChannel,
        remote: java.net.SocketAddress?,
        handshakeTimeoutMs: Long,
    ): AuthenticatedCandidate? {
        var candidateReader: NioReader? = null
        var accepted = false
        try {
            candidate.configureBlocking(false)
            candidate.socket().tcpNoDelay = true
            val rdr = NioReader(candidate, 65536, selectTimeoutMs = CANDIDATE_SELECT_TIMEOUT_MS)
            candidateReader = rdr

            return withTimeout(handshakeTimeoutMs) {
                val firstByte = rdr.readByte()
                if (firstByte != VdLifecycle.MSG_AUTH) {
                    log.warn(
                        "Rejected unauthenticated lifecycle connection from $remote: " +
                            "expected MSG_AUTH, got 0x${(firstByte.toInt() and 0xFF).toString(16)}",
                    )
                    return@withTimeout null
                }

                val receivedToken = ByteArray(VdLifecycle.AUTH_TOKEN_BYTES)
                rdr.readFully(receivedToken)
                if (!VdLifecycle.verifyAuthToken(expectedAuthToken, receivedToken)) {
                    log.warn("Rejected lifecycle connection from $remote: invalid session token")
                    return@withTimeout null
                }

                val msgType = rdr.readByte()
                if (msgType != VdLifecycle.MSG_DISPLAY_READY) {
                    log.warn(
                        "Unexpected post-auth message from $remote: 0x${(msgType.toInt() and 0xFF).toString(16)}",
                    )
                    return@withTimeout null
                }

                val readyDisplayId = rdr.readInt()
                val flags = rdr.readByte()
                val directInjection = (flags.toInt() and 1) != 0
                accepted = true
                AuthenticatedCandidate(candidate, rdr, readyDisplayId, directInjection)
            }
        } catch (e: TimeoutCancellationException) {
            if (!currentCoroutineContext().isActive) throw e
            log.warn("Timed out (${handshakeTimeoutMs}ms) waiting for lifecycle auth from $remote")
            return null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("Lifecycle auth failed from $remote: ${e.javaClass.simpleName}: ${e.message}")
            return null
        } finally {
            if (!accepted) {
                try {
                    candidateReader?.close()
                } catch (_: Exception) {}
                try {
                    candidate.close()
                } catch (_: Exception) {}
            }
        }
    }

    /**
     * Reads non-video messages from the VD server (stack empty).
     */
    private fun startCommandRelay() {
        commandRelayJob = scope.launch(Dispatchers.IO) {
            val rdr = reader ?: return@launch
            FileLog.i(TAG, "Command relay started")
            val end = commandRelayLoop(
                // readByteOrNull：类型字段永远在消息边界，对端关闭时返回 null 而不是抛
                // IOException("Channel closed: expected 1 bytes") —— 后者在旧实现里被记成 E。
                readType = { rdr.readByteOrNull() },
                shouldContinue = { isConnected },
                onMessage = { msgType -> handleRelayMessage(msgType) },
                log = fileRelayLog,
            )
            // 循环因对端关闭或故障退出时对外仍标记为未连接（原异常路径的语义）。
            if (end != RelayEnd.STOPPED) isConnected = false
        }
    }

    private suspend fun handleRelayMessage(msgType: Byte) {
        when (msgType) {
            VdLifecycle.MSG_STACK_EMPTY -> {
                FileLog.i(TAG, "VD stack empty")
                onStackEmpty?.invoke()
            }
            VdLifecycle.MSG_TEXT_COMMIT,
            VdLifecycle.MSG_TEXT_DELETE,
            VdLifecycle.MSG_TEXT_EDITOR_ACTION,
            VdLifecycle.MSG_TEXT_IME_STATE,
            -> handleTextRelay(msgType)
            VdLifecycle.MSG_DISPLAY_POWER -> handleDisplayPowerRelay()
            VdLifecycle.MSG_APP_UNINSTALL_REQUEST -> handleAppUninstallRelay()
            VdLifecycle.MSG_APP_FOREGROUND -> handleForegroundAppRelay()
            else -> {
                FileLog.w(TAG, "Unknown VD msg type: 0x${msgType.toString(16)}")
            }
        }
    }

    /** issue #338：处理 vd-server 下发的手机屏显示/隐藏指令（1 字节 payload）。 */
    private suspend fun handleDisplayPowerRelay() {
        val payload = readRelayPayload(VdLifecycle.MSG_DISPLAY_POWER)
        val visible = VdLifecycle.decodeDisplayPower(payload)
        if (visible == null) {
            FileLog.w(TAG, "Invalid display power payload: len=${payload.size} value=${payload.firstOrNull()}")
            return
        }
        FileLog.i(TAG, "Display power from VD server: visible=$visible")
        try {
            onDisplayPower?.invoke(visible)
        } catch (e: Exception) {
            FileLog.w(TAG, "onDisplayPower failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /** 安全加固：处理 vd-server 转发的应用卸载请求（UTF-8 包名），交由手机端弹出系统确认框。 */
    private suspend fun handleAppUninstallRelay() {
        val payload = readRelayPayload(VdLifecycle.MSG_APP_UNINSTALL_REQUEST)
        val pkg = VdLifecycle.decodeAppUninstallRequest(payload)
        if (pkg == null) {
            FileLog.w(TAG, "Invalid app uninstall request payload: len=${payload.size}")
            return
        }
        FileLog.i(TAG, "App uninstall request from VD server: $pkg")
        try {
            onAppUninstallRequest?.invoke(pkg)
        } catch (e: Exception) {
            FileLog.w(TAG, "onAppUninstallRequest failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /** issue #527：处理 vd-server 上报的 VD 前台应用变化（见 [VdLifecycle.MSG_APP_FOREGROUND]）。 */
    private suspend fun handleForegroundAppRelay() {
        val payload = readRelayPayload(VdLifecycle.MSG_APP_FOREGROUND)
        val state = VdLifecycle.decodeForegroundApp(payload)
        if (state == null) {
            FileLog.w(TAG, "Invalid app foreground payload: len=${payload.size}")
            return
        }
        FileLog.i(TAG, "App foreground from VD server: ${state.packageName ?: "<none>"}")
        try {
            onForegroundApp?.invoke(state.packageName)
        } catch (e: Exception) {
            FileLog.w(TAG, "onForegroundApp failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /** 读取 19647 relay 帧的 payload（长度 4 字节大端）。声明长度非法时抛 IO 结束 relay。 */
    private suspend fun readRelayPayload(msgType: Byte): ByteArray {
        val rdr = reader ?: throw IOException("relay reader closed")
        val len = rdr.readInt()
        if (len < 0 || len > TextInput.MAX_TEXT_BYTES) {
            // 声明长度非法：无法安全跳过，只能结束 relay 让上层重握手（绝不按声明值分配内存）
            throw IOException("Invalid text relay length $len for msg=0x${msgType.toString(16)}")
        }
        val payload = ByteArray(len)
        if (len > 0) rdr.readFully(payload)
        return payload
    }

    /**
     * issue #337：文本中继帧处理。
     *
     * 载荷经 [parseTextRelayPayload] 严格校验；非法帧记 W 丢弃但不打断 relay。
     * 文本操作回调返回 true/false 后，经 [onTextOperationResult] 上报给 ConnectionService
     * （转成 `ControlMsg.TEXT_INPUT_STATE` 回传车机）。
     */
    private suspend fun handleTextRelay(msgType: Byte) {
        val payload = readRelayPayload(msgType)
        val event = parseTextRelayPayload(msgType, payload)
        if (event == null) {
            FileLog.w(TAG, "Invalid text relay payload: msg=0x${msgType.toString(16)} len=${payload.size}")
            return
        }
        when (event) {
            is TextRelayEvent.Commit -> {
                val ok = safeTextOp { onTextCommit?.invoke(event.text) ?: false }
                FileLog.i(TAG, "Text commit bytes=${payload.size} ok=$ok")
                reportTextResult(ok)
            }
            is TextRelayEvent.Delete -> {
                val ok = safeTextOp { onTextDelete?.invoke(event.count) ?: false }
                FileLog.i(TAG, "Text delete count=${event.count} ok=$ok")
                reportTextResult(ok)
            }
            is TextRelayEvent.EditorAction -> {
                val ok = safeTextOp { onTextEditorAction?.invoke(event.action) ?: false }
                FileLog.i(TAG, "Text editor action=${event.action} ok=$ok")
                reportTextResult(ok)
            }
            is TextRelayEvent.ImeState -> {
                FileLog.i(TAG, "Text IME state=${event.state}")
                try {
                    onTextImeState?.invoke(event.state)
                } catch (e: Exception) {
                    FileLog.w(TAG, "onTextImeState failed: ${e.javaClass.simpleName}: ${e.message}")
                }
            }
        }
    }

    private fun safeTextOp(block: () -> Boolean): Boolean = try {
        block()
    } catch (e: Exception) {
        FileLog.w(TAG, "Text callback failed: ${e.javaClass.simpleName}: ${e.message}")
        false
    }

    private fun reportTextResult(ok: Boolean) {
        try {
            onTextOperationResult?.invoke(ok)
        } catch (e: Exception) {
            FileLog.w(TAG, "onTextOperationResult failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /**
     * Send CMD_STOP to the VD server to trigger graceful shutdown.
     *
     * Returns true when the byte was handed to the socket. A false return is
     * expected whenever the lifecycle channel is already gone — the engine's
     * `readLifecycleCommands()` treats the resulting EOF/IOException exactly
     * like CMD_STOP (sets running=false → finally cleanup()), so the teardown
     * still happens; the caller just must not assume it was graceful.
     *
     * ── 为什么内部换成工作线程写 ──
     * **主线程不能做 socket 写**：Android 会抛 `NetworkOnMainThreadException`。
     * 真机 2026-10-09 实测每次 `cleanupSession()` 都抛（它跑在 `Dispatchers.Main`），
     * 优雅 CMD_STOP **从未真正发出过**，每次都靠通道 EOF 或 shell kill 兜底 ——
     * 日志里的 "NetworkOnMainThreadException" 就是它。
     *
     * 换线程而不是把调用方改成 suspend：`disconnect()` 必须在写之后**同步**执行
     * （它释放 19647 的 ServerSocketChannel，re-handshake 路径紧接着就要重新
     * bind），投递到异步 scope 会引入端口占用竞态。写线程用 `Future.get(timeout)`
     * 同步汇合，对调用方保持"返回即已发出（或已失败）"的原语义。
     */
    fun stopVdServer(): Boolean = sendLifecycleCommand(
        command = VdLifecycle.CMD_STOP.toByte(),
        commandName = "CMD_STOP",
        threadName = "vd-cmd-stop",
        noChannelMessage = {
            "stopVdServer: no lifecycle channel (displayId=$displayId) — engine will be stopped by the shell kill instead"
        },
        writeFailureMessage = { ch, e ->
            // Was `Failed to send CMD_STOP: null` in every teardown: writeAll's
            // exception message is null on a closed socket, so the log looked
            // like a no-op even though the graceful stop had already failed and
            // the caller was about to escalate to pkill.
            "Failed to send CMD_STOP (${ch.isOpen}), falling back to shell kill: ${e.javaClass.simpleName}: ${e.message}"
        },
        timeoutMessage = { timeoutMs ->
            "CMD_STOP write still blocked after ${timeoutMs}ms (send buffer full?) — channel close will unblock it"
        },
    )

    /**
     * issue #337：请求 vd-server 把手机默认输入法切到无 UI IME（`CMD_ENABLE_TEXT_IME`）。
     *
     * 与 [stopVdServer] 相同的线程模型（主线程不能写 socket，工作线程同步汇合）；
     * 结果是异步的：vd-server 完成后经 19647 回 `MSG_TEXT_IME_STATE` → [onTextImeState]。
     * 返回 true 只代表字节已写出，不代表切换成功。
     */
    fun sendEnableTextIme(): Boolean = sendLifecycleCommand(
        command = VdLifecycle.CMD_ENABLE_TEXT_IME.toByte(),
        commandName = "CMD_ENABLE_TEXT_IME",
        threadName = "vd-cmd-ime",
        noChannelMessage = {
            "sendEnableTextIme: no lifecycle channel (displayId=$displayId)"
        },
        writeFailureMessage = { _, e ->
            "Failed to send CMD_ENABLE_TEXT_IME: ${e.javaClass.simpleName}: ${e.message}"
        },
        timeoutMessage = { timeoutMs ->
            "CMD_ENABLE_TEXT_IME write still blocked after ${timeoutMs}ms"
        },
    )

    /**
     * 经后台 daemon 线程向 19647 生命周期通道写入单字节控制命令，并在 [timeoutMs] 内同步汇合。
     */
    private fun sendLifecycleCommand(
        command: Byte,
        commandName: String,
        threadName: String,
        noChannelMessage: () -> String,
        writeFailureMessage: (SocketChannel, Exception) -> String,
        timeoutMessage: (Long) -> String,
        timeoutMs: Long = COMMAND_WRITE_JOIN_MS,
    ): Boolean {
        val ch = channel
        if (ch == null || !ch.isOpen) {
            FileLog.d(TAG, noChannelMessage())
            return false
        }
        val write = FutureTask(
            Callable {
                try {
                    synchronized(writeLock) {
                        writeBuf.clear()
                        writeBuf.put(command)
                        writeBuf.flip()
                        FrameCodec.writeAll(ch, writeBuf)
                    }
                    FileLog.i(TAG, "Sent $commandName to VD server")
                    true
                } catch (e: Exception) {
                    FileLog.w(TAG, writeFailureMessage(ch, e))
                    false
                }
            },
        )
        val worker = Thread(write, threadName).apply { isDaemon = true }
        worker.start()
        return try {
            // 正常 1 字节写 <1ms；上限只兜底"对端 TCP 缓冲满"的病态场景
            // （writeAll 自身有 5s deadline，超时后它自己收敛，不取消它）。
            write.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: java.util.concurrent.TimeoutException) {
            FileLog.w(TAG, timeoutMessage(timeoutMs))
            false
        } catch (e: java.util.concurrent.ExecutionException) {
            // Callable 全路径自带 catch，这里只防御 JVM 级异常（OOM 等）。
            FileLog.w(TAG, "$commandName write task aborted: ${e.cause?.javaClass?.simpleName}")
            false
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    fun disconnect() {
        isConnected = false
        commandRelayJob?.cancel()
        reader?.close()
        try {
            serverChannel?.close()
        } catch (_: Exception) {}
        try {
            channel?.close()
        } catch (_: Exception) {}
        serverChannel = null
        channel = null
        reader = null
        displayId = -1
        FileLog.i(TAG, "Disconnected from VD server lifecycle channel")
    }

    companion object {
        internal const val TAG = "VirtualDisplayClient"

        // Port the VD server reverse-connects to. Matches Ports.LIFECYCLE_PORT.
        const val SERVER_PORT = com.dilinkauto.protocol.Ports.LIFECYCLE_PORT
        // Lifecycle wire constants (MSG_DISPLAY_READY / MSG_STACK_EMPTY / CMD_STOP)
        // live in com.dilinkauto.protocol.VdLifecycle — shared with vd-server.

        /**
         * 单字节生命周期控制命令（[stopVdServer] / [sendEnableTextIme]）等待写线程汇合的毫秒上限。
         * 等待只为把"写失败/缓冲满"与"写成功"区分开，超时后放行调用方
         * （随之而来的 `disconnect()` 关 channel 会让写线程立即收敛）。
         */
        private const val COMMAND_WRITE_JOIN_MS = 1000L

        /** 单个回环候选连接完成首帧鉴权 + `MSG_DISPLAY_READY` 的默认超时（防恶意进程建连不发字节阻塞 accept）。 */
        internal const val DEFAULT_CANDIDATE_HANDSHAKE_TIMEOUT_MS = 2000L

        /** 候选鉴权期间 NioReader Selector 单次唤醒上限，确保超时后迅速收敛。 */
        private const val CANDIDATE_SELECT_TIMEOUT_MS = 100L
    }
}

/**
 * 命令 relay 的日志出口。
 *
 * [FileLog] 直接依赖 `android.util.Log`，在 JVM 单测里既不能被断言、也不该被触发，
 * 所以把 relay 用到的最小日志面抽成接口 —— issue #24 的回归钉子靠它区分 I/E。
 */
internal interface RelayLog {
    fun info(msg: String)
    fun warn(msg: String)
    fun error(msg: String, err: Throwable)
}

/** 命令 relay 循环的终止原因。 */
internal enum class RelayEnd {
    /** 对端在消息边界关闭：用户关车机 App、旋转重握手、会话结束 —— 正常断开。 */
    PEER_CLOSED,

    /** 本地 `disconnect()` 让循环条件失效，或无消息可读后自然退出。 */
    STOPPED,

    /** 真实故障（协议错位、读超时等），已经记 E。 */
    FAILED,
}

/**
 * 命令 relay 的单帧读循环。
 *
 * [readType] 读的是消息类型字段，永远位于消息边界，因此允许它返回 `null` 表示
 * 对端已关闭 —— 正常断开不应走异常路径，更不该记 E（issue #24）。
 * 协程取消必须原样上抛：吞掉取消会破坏 `cancelAndJoin()` 的语义。
 */
internal suspend fun commandRelayLoop(
    readType: suspend () -> Byte?,
    shouldContinue: () -> Boolean,
    onMessage: suspend (Byte) -> Unit,
    log: RelayLog,
): RelayEnd {
    return try {
        while (currentCoroutineContext().isActive && shouldContinue()) {
            val msgType = readType()
            if (msgType == null) {
                // 消息边界上的 EOF：用户关车机 App、旋转重握手、会话结束。
                log.info("Command relay closed by peer (EOF at message boundary)")
                return RelayEnd.PEER_CLOSED
            }
            onMessage(msgType)
        }
        RelayEnd.STOPPED
    } catch (e: CancellationException) {
        // 取消不是故障：原样上抛，否则 cancelAndJoin() 的语义被打断。
        throw e
    } catch (e: EOFException) {
        log.info("Command relay closed by peer (EOF)")
        RelayEnd.PEER_CLOSED
    } catch (e: AsynchronousCloseException) {
        // 本端 disconnect() 关 socket 时，正在阻塞的读线程被异步唤醒并抛此异常。
        // 这是预期的收尾路径（与对端关闭同义），是 I 不是 E（issue #24）。
        log.info("Command relay closed locally")
        RelayEnd.STOPPED
    } catch (e: ClosedChannelException) {
        // 本端关闭后再次读已关通道（对端关闭时 readByteOrNull 返回 null，不会走到这里）。
        // 同样是正常收尾，不记 E、不改变对外状态语义。
        log.info("Command relay closed locally")
        RelayEnd.STOPPED
    } catch (e: Exception) {
        log.error("Command relay error", e)
        RelayEnd.FAILED
    }
}

/** relay 在 App 里的真实日志出口。 */
private val fileRelayLog = object : RelayLog {
    override fun info(msg: String) = FileLog.i(VirtualDisplayClient.TAG, msg)
    override fun warn(msg: String) = FileLog.w(VirtualDisplayClient.TAG, msg)
    override fun error(msg: String, err: Throwable) = FileLog.e(VirtualDisplayClient.TAG, msg, err)
}
