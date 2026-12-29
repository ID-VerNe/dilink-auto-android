package com.dilinkauto.vdserver

import com.dilinkauto.protocol.VdSessionAuth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class PortAcceptorTest {

    @Test
    fun openAndBindOpensNonBlockingChannel() {
        val server = PortAcceptor.openAndBind(0, "127.0.0.1")
        try {
            assertTrue(server.isOpen)
            assertFalse(server.isBlocking)
            assertTrue(server.socket().reuseAddress)
            val port = (server.localAddress as InetSocketAddress).port
            assertTrue(port > 0)
        } finally {
            server.close()
        }
    }

    @Test
    fun acceptCarChannelAcceptsAllowedPeerWithValidAuthToken() {
        val server = PortAcceptor.openAndBind(0, "127.0.0.1")
        val port = (server.localAddress as InetSocketAddress).port
        val token = VdSessionAuth.newAuthToken()
        val done = CountDownLatch(1)
        var clientChannel: SocketChannel? = null
        var acceptedChannel: SocketChannel? = null

        val t = daemonThread("TestAccept") {
            acceptedChannel = PortAcceptor.acceptCarChannel(
                server = server,
                timeoutMs = 3000,
                socketBufBytes = 32768,
                isAllowedPeer = { true },
                isRunning = { true },
                expectedAuthToken = token,
            )
            done.countDown()
        }

        try {
            clientChannel = SocketChannel.open(InetSocketAddress("127.0.0.1", port))
            val hs = ByteBuffer.wrap(VdSessionAuth.encodeHandshake(token))
            while (hs.hasRemaining()) clientChannel.write(hs)
            val ack = ByteBuffer.allocate(1)
            while (ack.hasRemaining()) {
                val r = clientChannel.read(ack)
                assertTrue("Server closed before AUTH_OK", r > 0)
            }
            ack.flip()
            assertEquals(VdSessionAuth.AUTH_OK, ack.get())
            assertTrue(done.await(3, TimeUnit.SECONDS))
            assertNotNull(acceptedChannel)
            assertFalse(acceptedChannel!!.isBlocking)
            assertEquals(32768, acceptedChannel!!.socket().sendBufferSize)
            assertEquals(32768, acceptedChannel!!.socket().receiveBufferSize)
            assertTrue(acceptedChannel!!.socket().tcpNoDelay)
        } finally {
            runCatching { clientChannel?.close() }
            runCatching { acceptedChannel?.close() }
            runCatching { server.close() }
            t.interrupt()
        }
    }

    @Test
    fun acceptCarChannelRejectsDisallowedPeer() {
        val server = PortAcceptor.openAndBind(0, "127.0.0.1")
        val port = (server.localAddress as InetSocketAddress).port
        val token = VdSessionAuth.newAuthToken()
        val done = CountDownLatch(1)
        val refused = AtomicBoolean(false)
        var clientChannel: SocketChannel? = null
        var acceptedChannel: SocketChannel? = null

        val t = daemonThread("TestAcceptReject") {
            acceptedChannel = PortAcceptor.acceptCarChannel(
                server = server,
                timeoutMs = 500,
                socketBufBytes = 32768,
                isAllowedPeer = { false },
                isRunning = { true },
                onRefusedPeer = { refused.set(true) },
                expectedAuthToken = token,
            )
            done.countDown()
        }

        try {
            clientChannel = SocketChannel.open(InetSocketAddress("127.0.0.1", port))
            assertTrue(done.await(3, TimeUnit.SECONDS))
            assertNull("Disallowed peer should not be accepted", acceptedChannel)
            assertTrue("onRefusedPeer should be called", refused.get())
        } finally {
            runCatching { clientChannel?.close() }
            runCatching { server.close() }
            t.interrupt()
        }
    }

    @Test
    fun acceptCarChannelFailsClosedWhenAuthTokenMissingOrInvalid() {
        val server = PortAcceptor.openAndBind(0, "127.0.0.1")
        try {
            for (bad in listOf(null, "", "   ", "short", "zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz")) {
                val ch = PortAcceptor.acceptCarChannel(
                    server = server,
                    timeoutMs = 500,
                    socketBufBytes = 32768,
                    isAllowedPeer = { true },
                    isRunning = { true },
                    expectedAuthToken = bad,
                )
                assertNull("Missing/invalid auth token '$bad' must fail closed", ch)
            }
        } finally {
            runCatching { server.close() }
        }
    }

    @Test
    fun acceptCarChannelRejectsWrongAuthToken() {
        val server = PortAcceptor.openAndBind(0, "127.0.0.1")
        val port = (server.localAddress as InetSocketAddress).port
        val expected = VdSessionAuth.newAuthToken()
        val wrong = VdSessionAuth.newAuthToken()
        val done = CountDownLatch(1)
        val authFailed = AtomicBoolean(false)
        var clientChannel: SocketChannel? = null
        var acceptedChannel: SocketChannel? = null

        val t = daemonThread("TestAcceptWrongAuth") {
            acceptedChannel = PortAcceptor.acceptCarChannel(
                server = server,
                timeoutMs = 500,
                socketBufBytes = 32768,
                isAllowedPeer = { true },
                isRunning = { true },
                expectedAuthToken = expected,
                handshakeTimeoutMs = 300,
                onAuthFailed = { authFailed.set(true) },
            )
            done.countDown()
        }

        try {
            clientChannel = SocketChannel.open(InetSocketAddress("127.0.0.1", port))
            val hs = ByteBuffer.wrap(VdSessionAuth.encodeHandshake(wrong))
            while (hs.hasRemaining()) clientChannel.write(hs)
            assertTrue(done.await(3, TimeUnit.SECONDS))
            assertNull("Wrong auth token must be rejected", acceptedChannel)
            assertTrue("onAuthFailed should be called", authFailed.get())
        } finally {
            runCatching { clientChannel?.close() }
            runCatching { server.close() }
            t.interrupt()
        }
    }

    @Test
    fun acceptCarChannelWakesImmediatelyOnConnect() {
        val server = PortAcceptor.openAndBind(0, "127.0.0.1")
        val port = (server.localAddress as InetSocketAddress).port
        val token = VdSessionAuth.newAuthToken()
        val acceptedDone = CountDownLatch(1)
        var clientChannel: SocketChannel? = null
        var acceptedChannel: SocketChannel? = null

        val acceptThread = daemonThread("TestAcceptLatency") {
            acceptedChannel = PortAcceptor.acceptCarChannel(
                server = server,
                timeoutMs = 3000,
                socketBufBytes = 32768,
                isAllowedPeer = { true },
                isRunning = { true },
                expectedAuthToken = token,
            )
            acceptedDone.countDown()
        }

        try {
            // 让 acceptCarChannel 进入 Selector.select 等待后再发起连接
            Thread.sleep(30)
            val connectStartNs = System.nanoTime()
            clientChannel = SocketChannel.open(InetSocketAddress("127.0.0.1", port))
            val hs = ByteBuffer.wrap(VdSessionAuth.encodeHandshake(token))
            while (hs.hasRemaining()) clientChannel.write(hs)
            val ack = ByteBuffer.allocate(1)
            while (ack.hasRemaining()) {
                assertTrue(clientChannel.read(ack) > 0)
            }
            assertTrue(acceptedDone.await(1, TimeUnit.SECONDS))
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - connectStartNs)

            assertNotNull(acceptedChannel)
            assertTrue(
                "Selector 驱动的 acceptCarChannel 回环建连应 <50ms，实际=${elapsedMs}ms",
                elapsedMs < 50L,
            )
        } finally {
            runCatching { clientChannel?.close() }
            runCatching { acceptedChannel?.close() }
            runCatching { server.close() }
            acceptThread.interrupt()
        }
    }

    @Test
    fun acceptCarChannelHonorsIsRunningShutdown() {
        val server = PortAcceptor.openAndBind(0, "127.0.0.1")
        val token = VdSessionAuth.newAuthToken()
        val running = AtomicBoolean(true)
        val stopDone = CountDownLatch(1)
        var stopResult: SocketChannel? = null
        val stopThread = daemonThread("TestAcceptStop") {
            stopResult = PortAcceptor.acceptCarChannel(
                server = server,
                timeoutMs = 5000,
                socketBufBytes = 32768,
                isAllowedPeer = { true },
                isRunning = { running.get() },
                expectedAuthToken = token,
            )
            stopDone.countDown()
        }
        try {
            Thread.sleep(30)
            val stopStartNs = System.nanoTime()
            running.set(false)
            assertTrue("isRunning=false 应在 500ms 内退出", stopDone.await(500, TimeUnit.MILLISECONDS))
            val stopElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - stopStartNs)
            assertNull(stopResult)
            assertTrue("退出耗时应受 200ms 切片约束 (<400ms)，实际=${stopElapsedMs}ms", stopElapsedMs < 400L)
        } finally {
            runCatching { server.close() }
            stopThread.interrupt()
        }
    }
}
