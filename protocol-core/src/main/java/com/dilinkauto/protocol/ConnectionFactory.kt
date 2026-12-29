package com.dilinkauto.protocol

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import kotlin.coroutines.coroutineContext

/**
 * Factory for creating [Connection] instances via non-blocking TCP connect or accept.
 */
object ConnectionFactory {
    const val CONNECT_TIMEOUT_MS = 10000L
    private const val MIN_HANDSHAKE_REMAINING_MS = 500L

    suspend fun connect(host: String, port: Int, scope: CoroutineScope): Connection =
        connect(host, port, scope, CONNECT_TIMEOUT_MS)

    /**
     * @param timeoutMs deadline for the TCP handshake. A black-holed SYN used
     *   to spin `finishConnect()` forever (only the desktop's wrapper had a
     *   timeout); now the channel is closed and the connect fails.
     */
    suspend fun connect(
        host: String,
        port: Int,
        scope: CoroutineScope,
        timeoutMs: Long = CONNECT_TIMEOUT_MS,
    ): Connection =
        withContext(Dispatchers.IO) {
            val channel = SocketChannel.open()
            try {
                val deadline = System.currentTimeMillis() + timeoutMs
                connectNonBlocking(channel, host, port, timeoutMs, deadline)
                Connection(channel, scope)
            } catch (e: Exception) {
                try {
                    channel.close()
                } catch (_: Exception) {}
                throw e
            }
        }

    /**
     * 建立 TCP 连接并完成 vd-server 每会话密钥握手认证（端口 9638/9639/9640）。
     * 认证失败或未配置合法密钥时关闭 socket 并抛 [IOException]。
     */
    suspend fun connectAuthenticated(
        host: String,
        port: Int,
        authToken: String,
        scope: CoroutineScope,
        timeoutMs: Long = CONNECT_TIMEOUT_MS,
    ): Connection =
        withContext(Dispatchers.IO) {
            if (!VdSessionAuth.isValidAuthToken(authToken)) {
                throw IOException("Session auth token is missing or invalid (fail-closed)")
            }
            val channel = SocketChannel.open()
            try {
                val deadline = System.currentTimeMillis() + timeoutMs
                connectNonBlocking(channel, host, port, timeoutMs, deadline)
                val remainingMs = (deadline - System.currentTimeMillis())
                    .coerceIn(MIN_HANDSHAKE_REMAINING_MS, VdSessionAuth.DEFAULT_HANDSHAKE_TIMEOUT_MS)
                VdSessionAuth.writeClientHandshakeAndAwaitAck(channel, authToken, remainingMs)
                Connection(channel, scope)
            } catch (e: Exception) {
                try {
                    channel.close()
                } catch (_: Exception) {}
                throw e
            }
        }

    suspend fun accept(
        port: Int,
        scope: CoroutineScope,
    ): Connection = withContext(Dispatchers.IO) {
        val channel = ServerSocketChannel.open()
        channel.configureBlocking(false)
        channel.socket().reuseAddress = true
        channel.socket().bind(InetSocketAddress(port))
        try {
            Selector.open().use { selector ->
                channel.register(selector, SelectionKey.OP_ACCEPT)
                while (isActive) {
                    val accepted = channel.accept()
                    if (accepted != null) {
                        return@withContext Connection(accepted, scope)
                    }
                    awaitSelectorReady(selector, timeoutMs = 0L)
                }
            }
            throw CancellationException("Cancelled while accepting")
        } finally {
            channel.close()
        }
    }

    private suspend fun connectNonBlocking(
        channel: SocketChannel,
        host: String,
        port: Int,
        timeoutMs: Long,
        deadlineMs: Long,
    ) {
        channel.configureBlocking(false)
        if (channel.connect(InetSocketAddress(host, port))) return
        Selector.open().use { selector ->
            channel.register(selector, SelectionKey.OP_CONNECT)
            while (!channel.finishConnect()) {
                val remaining = deadlineMs - System.currentTimeMillis()
                if (remaining <= 0L) {
                    throw IOException("Connect to $host:$port timed out after ${timeoutMs}ms")
                }
                awaitSelectorReady(selector, remaining)
            }
        }
    }

    @OptIn(InternalCoroutinesApi::class)
    private suspend fun awaitSelectorReady(selector: Selector, timeoutMs: Long) {
        val handle = coroutineContext[Job]?.invokeOnCompletion(
            onCancelling = true,
            invokeImmediately = true,
        ) {
            selector.wakeup()
        }
        try {
            coroutineContext.ensureActive()
            if (timeoutMs <= 0L) {
                selector.select()
            } else {
                selector.select(timeoutMs)
            }
            selector.selectedKeys().clear()
        } finally {
            handle?.dispose()
        }
        coroutineContext.ensureActive()
    }
}
