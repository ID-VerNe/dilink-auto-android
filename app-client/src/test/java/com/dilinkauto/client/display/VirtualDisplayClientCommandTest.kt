package com.dilinkauto.client.display

import android.content.ContextWrapper
import com.dilinkauto.protocol.VdLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel

/**
 * [VirtualDisplayClient.stopVdServer] 与 [VirtualDisplayClient.sendEnableTextIme]
 * 共享单字节生命周期命令写入逻辑的 JVM 单测。
 */
class VirtualDisplayClientCommandTest {

    private fun newClient(
        scope: CoroutineScope,
        expectedAuthToken: ByteArray = VdLifecycle.generateAuthToken(),
    ): VirtualDisplayClient =
        VirtualDisplayClient(scope, ContextWrapper(null), expectedAuthToken = expectedAuthToken)

    private fun findFreePort(): Int = ServerSocket(0).use { it.localPort }

    /**
     * 建立环回生命周期连接并完成 `MSG_AUTH` + `MSG_DISPLAY_READY` 握手，返回已连接的客户端与对端 socket。
     */
    private fun connectOverLoopback(
        scope: CoroutineScope,
        displayId: Int = 7,
    ): Pair<VirtualDisplayClient, SocketChannel> {
        val port = findFreePort()
        val authToken = VdLifecycle.generateAuthToken()
        val client = newClient(scope, authToken)
        client.startListening(port)

        val peer = runBlocking {
            val acceptDeferred = async(Dispatchers.IO) {
                client.acceptConnection(port = port, timeoutMs = 5000)
            }
            val peerChannel = SocketChannel.open(InetSocketAddress("127.0.0.1", port))
            peerChannel.socket().soTimeout = 3000

            // 发送 MSG_AUTH + 32 字节令牌 + MSG_DISPLAY_READY + 4 字节 displayId + 1 字节 flags
            val handshake = ByteBuffer.allocate(1 + VdLifecycle.AUTH_TOKEN_BYTES + 1 + 4 + 1).apply {
                put(VdLifecycle.MSG_AUTH)
                put(authToken)
                put(VdLifecycle.MSG_DISPLAY_READY)
                putInt(displayId)
                put(1.toByte())
                flip()
            }
            while (handshake.hasRemaining()) {
                peerChannel.write(handshake)
            }

            assertTrue("环回生命周期握手应成功", acceptDeferred.await())
            peerChannel
        }

        return client to peer
    }

    private fun readSingleByte(channel: SocketChannel): Byte {
        val buf = ByteBuffer.allocate(1)
        val n = channel.read(buf)
        assertEquals("应从生命周期对端读到 1 字节命令", 1, n)
        return buf.get(0)
    }

    @Test
    fun `未连接时 stopVdServer 和 sendEnableTextIme 均返回 false`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val client = newClient(scope)
            assertFalse("未连接时 stopVdServer 应返回 false", client.stopVdServer())
            assertFalse("未连接时 sendEnableTextIme 应返回 false", client.sendEnableTextIme())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `已连接时 stopVdServer 和 sendEnableTextIme 分别写出对应控制字节`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var client: VirtualDisplayClient? = null
        var peer: SocketChannel? = null
        try {
            val connected = connectOverLoopback(scope)
            client = connected.first
            peer = connected.second

            assertTrue("已连接时 sendEnableTextIme 应返回 true", client.sendEnableTextIme())
            assertEquals(
                "对端应收到 CMD_ENABLE_TEXT_IME",
                VdLifecycle.CMD_ENABLE_TEXT_IME.toByte(),
                readSingleByte(peer),
            )

            assertTrue("已连接时 stopVdServer 应返回 true", client.stopVdServer())
            assertEquals(
                "对端应收到 CMD_STOP",
                VdLifecycle.CMD_STOP.toByte(),
                readSingleByte(peer),
            )

            client.disconnect()
            assertFalse("断开后 stopVdServer 应返回 false", client.stopVdServer())
            assertFalse("断开后 sendEnableTextIme 应返回 false", client.sendEnableTextIme())
        } finally {
            client?.disconnect()
            try {
                peer?.close()
            } catch (_: Exception) {}
            scope.cancel()
        }
    }

    @Test
    fun `发生 InterruptedException 时返回 false 并恢复线程中断标记`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var client: VirtualDisplayClient? = null
        var peer: SocketChannel? = null
        try {
            val connected = connectOverLoopback(scope)
            client = connected.first
            peer = connected.second

            val writeLockField = VirtualDisplayClient::class.java.getDeclaredField("writeLock").apply {
                isAccessible = true
            }
            val writeLock = writeLockField.get(client)!!

            // 持有 writeLock 阻塞工作线程，使调用线程在 FutureTask.get 处确定性触发 InterruptedException
            synchronized(writeLock) {
                try {
                    Thread.currentThread().interrupt()
                    assertFalse("被中断时 stopVdServer 应返回 false", client.stopVdServer())
                    assertTrue(
                        "stopVdServer 捕获 InterruptedException 后必须恢复中断标记",
                        Thread.currentThread().isInterrupted,
                    )
                } finally {
                    Thread.interrupted()
                }

                try {
                    Thread.currentThread().interrupt()
                    assertFalse("被中断时 sendEnableTextIme 应返回 false", client.sendEnableTextIme())
                    assertTrue(
                        "sendEnableTextIme 捕获 InterruptedException 后必须恢复中断标记",
                        Thread.currentThread().isInterrupted,
                    )
                } finally {
                    Thread.interrupted()
                }
            }
        } finally {
            Thread.interrupted()
            client?.disconnect()
            try {
                peer?.close()
            } catch (_: Exception) {}
            scope.cancel()
        }
    }
}
