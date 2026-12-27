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
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * issue #527：生命周期 relay 消费 `MSG_APP_FOREGROUND`（VD 前台应用变化）并回调
 * `onForegroundApp`；非法 payload 只丢不回调、不打断 relay。
 *
 * 复用 [VirtualDisplayClientCommandTest] 的环回握手方式，对端按
 * `type(1) + length(4 大端) + payload` 写帧。
 */
class VirtualDisplayClientForegroundAppTest {

    private fun findFreePort(): Int = ServerSocket(0).use { it.localPort }

    private fun connectOverLoopback(scope: CoroutineScope): Pair<VirtualDisplayClient, SocketChannel> {
        val port = findFreePort()
        val authToken = VdLifecycle.generateAuthToken()
        val client = VirtualDisplayClient(scope, ContextWrapper(null), expectedAuthToken = authToken)
        client.startListening(port)

        val peer = runBlocking {
            val acceptDeferred = async(Dispatchers.IO) {
                client.acceptConnection(port = port, timeoutMs = 5000)
            }
            val peerChannel = SocketChannel.open(InetSocketAddress("127.0.0.1", port))
            peerChannel.socket().soTimeout = 3000
            val handshake = ByteBuffer.allocate(1 + VdLifecycle.AUTH_TOKEN_BYTES + 1 + 4 + 1).apply {
                put(VdLifecycle.MSG_AUTH)
                put(authToken)
                put(VdLifecycle.MSG_DISPLAY_READY)
                putInt(7)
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

    private fun sendFrame(peer: SocketChannel, msgType: Byte, payload: ByteArray) {
        val buf = ByteBuffer.allocate(5 + payload.size).apply {
            put(msgType)
            putInt(payload.size)
            put(payload)
            flip()
        }
        while (buf.hasRemaining()) {
            peer.write(buf)
        }
    }

    @Test
    fun `foreground app frames reach callback and malformed payload is dropped`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var peer: SocketChannel? = null
        val received = Collections.synchronizedList(mutableListOf<String?>())
        val twoCallbacks = CountDownLatch(2)
        try {
            val connected = connectOverLoopback(scope)
            val c = connected.first
            val p = connected.second
            peer = p
            c.onForegroundApp = { pkg ->
                received += pkg
                twoCallbacks.countDown()
            }

            sendFrame(p, VdLifecycle.MSG_APP_FOREGROUND, VdLifecycle.encodeForegroundApp("com.music.player"))
            // 畸形帧：非法标记，必须丢弃且不回调
            sendFrame(p, VdLifecycle.MSG_APP_FOREGROUND, byteArrayOf(9, 1, 2))
            sendFrame(p, VdLifecycle.MSG_APP_FOREGROUND, VdLifecycle.encodeForegroundApp(null))

            assertTrue("应收到前台包名与空前台两次回调", twoCallbacks.await(5, TimeUnit.SECONDS))
            assertEquals(
                listOf("com.music.player", null),
                synchronized(received) { received.toList() },
            )
            c.disconnect()
        } finally {
            try {
                peer?.close()
            } catch (_: Exception) {}
            scope.cancel()
        }
    }
}
