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
import java.net.SocketTimeoutException
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.security.cert.X509Certificate
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.coroutines.coroutineContext

/**
 * Factory for creating [Connection] instances via non-blocking TCP connect or accept.
 */
object ConnectionFactory {
    const val CONNECT_TIMEOUT_MS = 10000L
    const val TLS_HANDSHAKE_TIMEOUT_MS = 10000L
    private const val MIN_HANDSHAKE_REMAINING_MS = 500L
    private const val TLS_ACCEPT_POLL_MS = 500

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

    /**
     * 建立控制通道（端口 9637）双向 TLS 连接，出示客户端证书并校验证书链/固定指纹。
     * 任何证书缺失、过期、校验失败或明文服务均 fail-closed 抛 [IOException]，绝不降级明文 TCP。
     */
    @OptIn(InternalCoroutinesApi::class)
    suspend fun connectTls(
        host: String,
        port: Int,
        tlsConfig: ControlTlsConfig,
        scope: CoroutineScope,
        timeoutMs: Long = CONNECT_TIMEOUT_MS,
    ): Connection = withContext(Dispatchers.IO) {
        val sslContext = ControlTls.buildSslContext(tlsConfig)
        val socket = sslContext.socketFactory.createSocket() as SSLSocket
        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion(
            onCancelling = true,
            invokeImmediately = true,
        ) {
            runCatching { socket.close() }
        }
        try {
            val deadline = System.currentTimeMillis() + timeoutMs
            ControlTls.configureEnabledProtocols(socket)
            socket.tcpNoDelay = true
            socket.keepAlive = true
            socket.connect(InetSocketAddress(host, port), timeoutMs.toInt().coerceAtLeast(1))
            val remaining = (deadline - System.currentTimeMillis())
                .coerceIn(MIN_HANDSHAKE_REMAINING_MS, timeoutMs)
            socket.soTimeout = remaining.toInt()
            socket.startHandshake()
            val peerCert = extractPeerCertificate(socket)
            socket.soTimeout = 0
            Connection(
                sslSocket = socket,
                scope = scope,
                localCertificate = tlsConfig.identity.certificate,
                peerCertificate = peerCert,
            )
        } catch (e: CancellationException) {
            runCatching { socket.close() }
            throw e
        } catch (e: Exception) {
            runCatching { socket.close() }
            throw e
        } finally {
            cancelHandle?.dispose()
        }
    }

    /**
     * 监听并接受控制通道（端口 9637）双向 TLS 连接（强制要求客户端证书）。
     * 任何缺失/非法客户端证书或明文 TCP 探针均立即关闭 socket 并抛异常（fail-closed）。
     */
    @OptIn(InternalCoroutinesApi::class)
    suspend fun acceptTls(
        port: Int,
        tlsConfig: ControlTlsConfig,
        scope: CoroutineScope,
        handshakeTimeoutMs: Long = TLS_HANDSHAKE_TIMEOUT_MS,
    ): Connection = withContext(Dispatchers.IO) {
        val sslContext = ControlTls.buildSslContext(tlsConfig)
        val serverSocket = sslContext.serverSocketFactory.createServerSocket() as SSLServerSocket
        serverSocket.reuseAddress = true
        serverSocket.bind(InetSocketAddress(port))
        serverSocket.soTimeout = TLS_ACCEPT_POLL_MS
        ControlTls.configureEnabledProtocols(serverSocket)
        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion(
            onCancelling = true,
            invokeImmediately = true,
        ) {
            runCatching { serverSocket.close() }
        }
        try {
            while (isActive) {
                val client = try {
                    serverSocket.accept() as SSLSocket
                } catch (_: SocketTimeoutException) {
                    coroutineContext.ensureActive()
                    continue
                }
                return@withContext completeAcceptedTls(client, tlsConfig, scope, handshakeTimeoutMs)
            }
            throw CancellationException("Cancelled while accepting TLS connection")
        } finally {
            cancelHandle?.dispose()
            runCatching { serverSocket.close() }
        }
    }

    private fun completeAcceptedTls(
        client: SSLSocket,
        tlsConfig: ControlTlsConfig,
        scope: CoroutineScope,
        handshakeTimeoutMs: Long,
    ): Connection = try {
        ControlTls.configureEnabledProtocols(client)
        client.tcpNoDelay = true
        client.keepAlive = true
        client.soTimeout = handshakeTimeoutMs.toInt().coerceAtLeast(1)
        client.startHandshake()
        val peerCert = extractPeerCertificate(client)
        client.soTimeout = 0
        Connection(
            sslSocket = client,
            scope = scope,
            localCertificate = tlsConfig.identity.certificate,
            peerCertificate = peerCert,
        )
    } catch (e: Exception) {
        runCatching { client.close() }
        throw e
    }

    private fun extractPeerCertificate(socket: SSLSocket): X509Certificate {
        val cert = socket.session.peerCertificates?.firstOrNull() as? X509Certificate
            ?: throw IOException("TLS peer did not present a valid X.509 certificate (fail-closed)")
        cert.checkValidity()
        return cert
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
