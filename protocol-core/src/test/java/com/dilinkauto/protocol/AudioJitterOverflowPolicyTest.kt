package com.dilinkauto.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 钉住 issue #536 引入的溢出策略与容量解耦（`AudioJitterBuffer` 的公开行为变更面）。
 *
 * 既有 [AudioJitterBufferTest] 原样保留：不传策略时默认仍是 `DROP_OLDEST`、几何仍是
 * `2 × target`。本类只覆盖新增的两件事：
 *  - `AudioJitterOverflowPolicy.DROP_NEWEST`：满时丢刚到的帧、队首不动，`droppedNewest` 单独计数；
 *  - `capacityFrames`：容量与目标水位解耦（targetFrames 不变，只改队列上限）。
 */
class AudioJitterOverflowPolicyTest {

    // ── 默认值兼容 ──

    @Test
    fun `default constructor keeps legacy drop oldest geometry`() {
        val b = AudioJitterBuffer<Int>(150)
        assertEquals(AudioJitterOverflowPolicy.DROP_OLDEST, b.overflowPolicy)
        assertEquals(8, b.targetFrames)
        assertEquals(16, b.capacity)
    }

    // ── DROP_NEWEST ──

    @Test
    fun `drop newest discards the incoming frame and keeps the head`() {
        val b = AudioJitterBuffer<Int>(150, AudioJitterOverflowPolicy.DROP_NEWEST) // capacity 16
        for (i in 0 until 16) assertEquals(0, b.enqueue(i))
        assertEquals(16, b.size)

        // 第 17 帧：满 → 丢弃刚到的那一帧，返回 1
        assertEquals(1, b.enqueue(16))
        assertEquals(16, b.size)
        assertEquals(0L, b.droppedOldest)
        assertEquals(1L, b.droppedNewest)

        // 队首没被跳过：FIFO 仍是 0..15，16 不在队列里
        assertEquals(0, b.poll())
        assertEquals(15, b.size)
        // 腾出一格后新帧可以正常入队（17 而不是被丢弃的 16）
        assertEquals(0, b.enqueue(17))
        assertEquals(16, b.size)
        assertEquals(1L, b.droppedNewest)
        assertEquals(listOf(1, 2, 3), (0 until 3).map { b.poll() })
    }

    @Test
    fun `drop newest returns frames in original order and never exceeds capacity`() {
        val b = AudioJitterBuffer<Int>(60, AudioJitterOverflowPolicy.DROP_NEWEST) // target 3, capacity 6
        // 连续灌 20 帧：只有前 6 帧留下，其余 14 帧被记为 droppedNewest
        val returns = (0 until 20).map { b.enqueue(it) }
        assertEquals(List(6) { 0 } + List(14) { 1 }, returns)
        assertEquals(6, b.size)
        assertEquals(14L, b.droppedNewest)
        assertEquals(0L, b.droppedOldest)
        assertEquals(listOf(0, 1, 2, 3, 4, 5), (0 until 6).map { b.poll() })
        assertEquals(null, b.poll())
    }

    @Test
    fun `clear keeps both drop counters`() {
        val b = AudioJitterBuffer<Int>(60, AudioJitterOverflowPolicy.DROP_NEWEST) // capacity 6
        for (i in 0 until 7) b.enqueue(i) // 第 7 帧丢新
        assertEquals(1L, b.droppedNewest)
        b.clear()
        assertEquals(0, b.size)
        assertEquals(1L, b.droppedNewest)
        assertEquals(0L, b.droppedOldest)
    }

    // ── capacityFrames：容量与目标水位解耦 ──

    @Test
    fun `capacity override enlarges the queue without changing target frames`() {
        val b = AudioJitterBuffer<Int>(150, AudioJitterOverflowPolicy.DROP_NEWEST, capacityFrames = 24)
        assertEquals(8, b.targetFrames) // 起播/恢复判据不变
        assertEquals(24, b.capacity)
        assertFalse(b.hasReachedTarget())
        for (i in 0 until 24) assertEquals(0, b.enqueue(i))
        assertEquals(24, b.size)
        assertEquals(1, b.enqueue(24))
        assertEquals(1L, b.droppedNewest)
    }

    @Test
    fun `capacity override also applies to legacy drop oldest`() {
        val b = AudioJitterBuffer<Int>(150, AudioJitterOverflowPolicy.DROP_OLDEST, capacityFrames = 20)
        assertEquals(8, b.targetFrames)
        assertEquals(20, b.capacity)
        for (i in 0 until 20) assertEquals(0, b.enqueue(i))
        assertEquals(1, b.enqueue(20)) // 丢弃最旧的 0
        assertEquals(1L, b.droppedOldest)
        assertEquals(0L, b.droppedNewest)
        assertEquals(1, b.poll())
    }

    @Test
    fun `capacity override rejects values below target frames`() {
        val e = assertThrows(IllegalArgumentException::class.java) {
            AudioJitterBuffer<Int>(150, capacityFrames = 7) // targetFrames = 8
        }
        assertTrue(e.message!!.contains("capacityFrames"))
    }

    @Test
    fun `capacity override equal to target frames is allowed`() {
        val b = AudioJitterBuffer<Int>(150, capacityFrames = 8)
        assertEquals(8, b.targetFrames)
        assertEquals(8, b.capacity)
    }
}
