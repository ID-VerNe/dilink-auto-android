package com.dilinkauto.protocol

import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.coroutines.coroutineContext

/**
 * vd-server 每会话随机密钥握手协议（端口 9638/9639/9640）。
 *
 * 设计约束：
 *  - 密钥通过进程环境变量 [ENV_AUTH_TOKEN] 传入 vd-server，不进 `app_process` argv、
 *    不落 `/sdcard/` 共享存储、不打入任何日志；
 *  - 认证只在 TCP 建连后的首个握手包完成，认证通过后视频（H.264）与音频（AAC）流循环
 *    零额外开销；
 *  - 服务端校验使用 [MessageDigest.isEqual] 常量时间比对，并在未配置合法密钥时 fail-closed
 *    拒绝所有连接（绝不静默退回无认证 accept-any 模式）。
 *
 * 线上格式：
 *  - Client → Server: `MAGIC (4B: "DLA1") + tokenLen (2B big-endian) + tokenUtf8 (tokenLen B)`
 *  - Server → Client: 认证成功回 1 字节 [AUTH_OK] (`0x01`)；失败则立即关闭连接。
 */
object VdSessionAuth {

    /** 传递给 vd-server 进程的环境变量名（避免出现在 argv 与 `/sdcard/` 文件中）。 */
    const val ENV_AUTH_TOKEN = "DILINK_AUTH_TOKEN"

    /** 256-bit 随机密钥（32 字节 = 64 个十六进制字符，远高于 128-bit 下限）。 */
    const val DEFAULT_TOKEN_BYTES = 32

    /** 最低 128-bit 熵（32 个十六进制字符）。 */
    const val MIN_TOKEN_HEX_LENGTH = 32

    /** 上限 512-bit（128 个十六进制字符），限制单次握手分配上界。 */
    const val MAX_TOKEN_HEX_LENGTH = 128

    /** 握手魔数："DLA1"（DiLink Auth v1），与 FrameCodec 帧头（0x444C）区分开。 */
    val HANDSHAKE_MAGIC = byteArrayOf('D'.code.toByte(), 'L'.code.toByte(), 'A'.code.toByte(), '1'.code.toByte())

    /** 认证通过的 1 字节应答。 */
    const val AUTH_OK: Byte = 0x01

    /** 默认握手超时（毫秒）：覆盖慢车机 TCP 建连后的首包延迟，同时防止空连接占坑。 */
    const val DEFAULT_HANDSHAKE_TIMEOUT_MS = 2_000L

    private val HEX_CHARS = "0123456789abcdef".toCharArray()
    private val TOKEN_HEX_REGEX = Regex("^[0-9A-Fa-f]{$MIN_TOKEN_HEX_LENGTH,$MAX_TOKEN_HEX_LENGTH}$")
    private val secureRandom = SecureRandom()

    /** 生成 256-bit 高熵每会话密钥（64 位小写十六进制字符串）。 */
    fun newAuthToken(): String {
        val bytes = ByteArray(DEFAULT_TOKEN_BYTES)
        secureRandom.nextBytes(bytes)
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = HEX_CHARS[v ushr 4]
            out[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(out)
    }

    /** 校验密钥是否满足最低 128-bit 十六进制格式要求。 */
    fun isValidAuthToken(token: String?): Boolean {
        val trimmed = token?.trim().orEmpty()
        return TOKEN_HEX_REGEX.matches(trimmed)
    }

    /**
     * 常量时间比对客户端提交的密钥字节与本会话期望密钥。
     *
     * 未配置合法期望密钥时直接返回 false（fail-closed）。
     */
    fun verifyTokenConstantTime(expectedToken: String?, receivedBytes: ByteArray): Boolean {
        if (!isValidAuthToken(expectedToken)) return false
        val expectedBytes = expectedToken!!.trim().toByteArray(Charsets.UTF_8)
        return MessageDigest.isEqual(expectedBytes, receivedBytes)
    }

    /** 编码客户端握手载荷：`MAGIC(4) + len(2, BE) + tokenBytes`。 */
    fun encodeHandshake(token: String): ByteArray {
        require(isValidAuthToken(token)) { "Session auth token is missing or invalid" }
        val tokenBytes = token.trim().toByteArray(Charsets.UTF_8)
        val buf = ByteBuffer.allocate(HANDSHAKE_MAGIC.size + 2 + tokenBytes.size)
            .order(ByteOrder.BIG_ENDIAN)
        buf.put(HANDSHAKE_MAGIC)
        buf.putShort(tokenBytes.size.toShort())
        buf.put(tokenBytes)
        return buf.array()
    }

    /**
     * 客户端侧（非阻塞协程）：向已连接的 [channel] 发送会话密钥并等待服务端 1 字节 [AUTH_OK]。
     *
     * @throws IOException 密钥非法、超时、对端关闭或应答非 [AUTH_OK]。
     */
    suspend fun writeClientHandshakeAndAwaitAck(
        channel: SocketChannel,
        token: String,
        timeoutMs: Long = DEFAULT_HANDSHAKE_TIMEOUT_MS,
    ) {
        if (!isValidAuthToken(token)) {
            throw IOException("Session auth token is missing or invalid (fail-closed)")
        }
        val deadline = System.currentTimeMillis() + timeoutMs
        val outBuf = ByteBuffer.wrap(encodeHandshake(token))
        val selector = Selector.open()
        try {
            writeAllSuspending(channel, outBuf, selector, deadline)
            val ackBuf = ByteBuffer.allocate(1)
            readAllSuspending(channel, ackBuf, selector, deadline)
            ackBuf.flip()
            val ack = ackBuf.get()
            if (ack != AUTH_OK) {
                throw IOException("vd-server rejected auth handshake (unexpected ack=0x${Integer.toHexString(ack.toInt() and 0xFF)})")
            }
        } finally {
            runCatching { selector.close() }
        }
    }

    /**
     * 服务端侧（非阻塞轮询）：在 [channel] 上读取客户端握手并常量时间校验 [expectedToken]。
     *
     * 未配置合法 [expectedToken] 时直接返回 false（fail-closed）；认证通过时回写 1 字节 [AUTH_OK]。
     */
    fun readAndVerifyServerHandshake(
        channel: SocketChannel,
        expectedToken: String?,
        timeoutMs: Long = DEFAULT_HANDSHAKE_TIMEOUT_MS,
        isRunning: () -> Boolean = { true },
    ): Boolean {
        if (!isValidAuthToken(expectedToken)) return false
        val deadline = System.currentTimeMillis() + timeoutMs
        return try {
            val header = ByteBuffer.allocate(HANDSHAKE_MAGIC.size + 2).order(ByteOrder.BIG_ENDIAN)
            if (!readFullyNonBlocking(channel, header, deadline, isRunning)) return false
            header.flip()
            for (expectedByte in HANDSHAKE_MAGIC) {
                if (header.get() != expectedByte) return false
            }
            val tokenLen = header.short.toInt() and 0xFFFF
            if (tokenLen < MIN_TOKEN_HEX_LENGTH || tokenLen > MAX_TOKEN_HEX_LENGTH) return false
            val tokenBuf = ByteBuffer.allocate(tokenLen)
            if (!readFullyNonBlocking(channel, tokenBuf, deadline, isRunning)) return false
            val received = tokenBuf.array()
            if (!verifyTokenConstantTime(expectedToken, received)) return false
            val ack = ByteBuffer.wrap(byteArrayOf(AUTH_OK))
            writeFullyNonBlocking(channel, ack, deadline, isRunning)
        } catch (_: Exception) {
            false
        }
    }
}

private const val SELECT_SLICE_MS = 200L

private suspend fun writeAllSuspending(
    channel: SocketChannel,
    buf: ByteBuffer,
    selector: Selector,
    deadlineMs: Long,
) {
    while (buf.hasRemaining()) {
        if (channel.write(buf) > 0) continue
        val remaining = deadlineMs - System.currentTimeMillis()
        if (remaining <= 0L) {
            throw IOException("Timed out writing vd-server auth handshake")
        }
        awaitChannelReadySuspending(channel, selector, SelectionKey.OP_WRITE, remaining)
    }
}

private suspend fun readAllSuspending(
    channel: SocketChannel,
    buf: ByteBuffer,
    selector: Selector,
    deadlineMs: Long,
) {
    while (buf.hasRemaining()) {
        val read = channel.read(buf)
        if (read < 0) {
            throw IOException("vd-server rejected auth handshake (connection closed)")
        }
        if (read > 0) continue
        val remaining = deadlineMs - System.currentTimeMillis()
        if (remaining <= 0L) {
            throw IOException("Timed out waiting for vd-server auth ack")
        }
        awaitChannelReadySuspending(channel, selector, SelectionKey.OP_READ, remaining)
    }
}

@Suppress("ReturnCount")
private fun readFullyNonBlocking(
    channel: SocketChannel,
    buf: ByteBuffer,
    deadlineMs: Long,
    isRunning: () -> Boolean,
): Boolean {
    val selector = Selector.open()
    return try {
        while (buf.hasRemaining()) {
            if (!isRunning()) return false
            val n = channel.read(buf)
            if (n < 0) return false
            if (n == 0 && !awaitRemainingBlocking(channel, selector, SelectionKey.OP_READ, deadlineMs)) {
                return false
            }
        }
        true
    } finally {
        runCatching { selector.close() }
    }
}

@Suppress("ReturnCount")
private fun writeFullyNonBlocking(
    channel: SocketChannel,
    buf: ByteBuffer,
    deadlineMs: Long,
    isRunning: () -> Boolean,
): Boolean {
    val selector = Selector.open()
    return try {
        while (buf.hasRemaining()) {
            if (!isRunning()) return false
            val n = channel.write(buf)
            if (n == 0 && !awaitRemainingBlocking(channel, selector, SelectionKey.OP_WRITE, deadlineMs)) {
                return false
            }
        }
        true
    } finally {
        runCatching { selector.close() }
    }
}

private fun awaitRemainingBlocking(
    channel: SocketChannel,
    selector: Selector,
    ops: Int,
    deadlineMs: Long,
): Boolean {
    val remaining = deadlineMs - System.currentTimeMillis()
    if (remaining <= 0L) return false
    awaitChannelReadyBlocking(channel, selector, ops, remaining)
    return true
}

@OptIn(InternalCoroutinesApi::class)
private suspend fun awaitChannelReadySuspending(
    channel: SocketChannel,
    selector: Selector,
    ops: Int,
    timeoutMs: Long,
) {
    channel.register(selector, ops)
    val handle = coroutineContext[Job]?.invokeOnCompletion(
        onCancelling = true,
        invokeImmediately = true,
    ) {
        selector.wakeup()
    }
    try {
        coroutineContext.ensureActive()
        selector.select(timeoutMs.coerceAtLeast(1L))
        selector.selectedKeys().clear()
    } finally {
        handle?.dispose()
    }
    coroutineContext.ensureActive()
}

private fun awaitChannelReadyBlocking(
    channel: SocketChannel,
    selector: Selector,
    ops: Int,
    remainingMs: Long,
) {
    channel.register(selector, ops)
    selector.select(minOf(remainingMs, SELECT_SLICE_MS).coerceAtLeast(1L))
    selector.selectedKeys().clear()
}
