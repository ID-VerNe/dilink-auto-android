package com.dilinkauto.vdserver

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class LifecycleWriterTest {

    @Test
    fun enqueueFormatsMessageWithPayloadCorrectly() {
        val sent = CopyOnWriteArrayList<ByteArray>()
        val latch = CountDownLatch(1)
        val writer = LifecycleWriter(
            running = { true },
            capacity = 4,
            writeBuffer = { buf ->
                val arr = ByteArray(buf.remaining())
                buf.get(arr)
                sent.add(arr)
                latch.countDown()
            }
        )
        writer.start()

        val payload = byteArrayOf(1, 2, 3, 4)
        writer.enqueue(0x42.toByte(), payload)

        assertTrue(latch.await(2, TimeUnit.SECONDS))
        writer.close()

        assertEquals(1, sent.size)
        val expected = ByteBuffer.allocate(9).apply {
            put(0x42.toByte())
            putInt(4)
            put(payload)
        }.array()
        assertArrayEquals(expected, sent[0])
    }

    @Test
    fun enqueueFormatsEmptyPayloadAsSingleByte() {
        val sent = CopyOnWriteArrayList<ByteArray>()
        val latch = CountDownLatch(1)
        val writer = LifecycleWriter(
            running = { true },
            capacity = 4,
            writeBuffer = { buf ->
                val arr = ByteArray(buf.remaining())
                buf.get(arr)
                sent.add(arr)
                latch.countDown()
            }
        )
        writer.start()

        writer.enqueue(0x10.toByte(), ByteArray(0))

        assertTrue(latch.await(2, TimeUnit.SECONDS))
        writer.close()

        assertEquals(1, sent.size)
        assertArrayEquals(byteArrayOf(0x10.toByte()), sent[0])
    }

    @Test
    fun enqueueRejectsWhenNotRunning() {
        val sent = CopyOnWriteArrayList<ByteArray>()
        val writer = LifecycleWriter(
            running = { false },
            capacity = 4,
            writeBuffer = { buf ->
                val arr = ByteArray(buf.remaining())
                buf.get(arr)
                sent.add(arr)
            }
        )
        writer.start()

        writer.enqueue(0x10.toByte(), ByteArray(0))
        writer.close()

        assertTrue(sent.isEmpty())
    }

    @Test
    fun enqueueWhenNotRunningRoutesDropThroughLogNotWriteBuffer() {
        // 回归钉子（issue #340 / #337）：running=false 时被拒入队的记录必须走
        // `log` 回调留痕，而不是误进 `writeBuffer`。历史缺陷是尾随 lambda 被绑到
        // 末位函数参数（log）而非 running，写线程什么都不发；这里钉死两者归属。
        val droppedLogs = CopyOnWriteArrayList<String>()
        val sent = CopyOnWriteArrayList<ByteArray>()
        val writer = LifecycleWriter(
            running = { false },
            capacity = 4,
            writeBuffer = { buf ->
                val arr = ByteArray(buf.remaining())
                buf.get(arr)
                sent.add(arr)
            },
            log = { msg -> droppedLogs.add(msg) }
        )
        writer.start()

        writer.enqueue(0x10.toByte(), ByteArray(0))
        writer.close()

        assertTrue("被拒记录不得进 writeBuffer", sent.isEmpty())
        assertEquals(1, droppedLogs.size)
        assertTrue("丢弃记录必须经 log 留痕", droppedLogs[0].contains("not running"))
    }

    @Test
    fun dropsWhenQueueIsFull() {
        val unblock = CountDownLatch(1)
        val received = CountDownLatch(1)
        val writer = LifecycleWriter(
            running = { true },
            capacity = 2,
            writeBuffer = {
                received.countDown()
                unblock.await(2, TimeUnit.SECONDS)
            }
        )
        writer.start()

        // First item blocks in writeBuffer
        writer.enqueue(1.toByte(), ByteArray(0))
        assertTrue(received.await(2, TimeUnit.SECONDS))

        // Fill capacity (2 items in queue)
        writer.enqueue(2.toByte(), ByteArray(0))
        writer.enqueue(3.toByte(), ByteArray(0))

        // This one should be dropped silently
        writer.enqueue(4.toByte(), ByteArray(0))

        unblock.countDown()
        writer.close()
    }
}
