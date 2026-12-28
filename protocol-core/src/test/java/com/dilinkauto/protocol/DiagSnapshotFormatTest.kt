package com.dilinkauto.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 快照单行序列化、≤ 4 KB 截断与文件环形裁剪（issue #533，[DiagSnapshot]）。
 *
 * 现场取回的是日志文本，格式必须可 grep、可被 `k=v` 解析，且绝不能因为一条超长字段
 * 把日志行撑爆或被换行截断；文件环形只保留最新 20 条。
 */
class DiagSnapshotFormatTest {

    @Test
    fun `单行格式以固定标记开头并保持字段顺序`() {
        val line = DiagSnapshot.format(
            listOf("src" to "phone", "reason" to "stall", "gapMs" to "2010", "rssi" to "-58"),
        )
        assertEquals("[DiagSnapshot] src=phone reason=stall gapMs=2010 rssi=-58", line)
    }

    @Test
    fun `空字段只输出标记`() {
        assertEquals("[DiagSnapshot]", DiagSnapshot.format(emptyList()))
    }

    @Test
    fun `值清洗为可打印 ASCII 且不含空白与等号`() {
        assertEquals("a_b_c_d_e", DiagSnapshot.sanitizeValue("a b\tc\nd=e"))
        assertEquals("___", DiagSnapshot.sanitizeValue("中 文"))
        val line = DiagSnapshot.format(listOf("pkg" to "com.x y=z", "k" to "line1\nline2"))
        assertEquals("[DiagSnapshot] pkg=com.x_y_z k=line1_line2", line)
        assertEquals("单行：不得含换行", 1, line.lines().size)
    }

    @Test
    fun `单个超长值被截断到上限`() {
        val sanitized = DiagSnapshot.sanitizeValue("x".repeat(500))
        assertEquals(DiagSnapshot.MAX_VALUE_CHARS, sanitized.length)
        assertTrue("截断后缀为 ASCII 省略号", sanitized.endsWith("..."))
        val exact = "y".repeat(DiagSnapshot.MAX_VALUE_CHARS)
        assertEquals("恰好等于上限不截断", exact, DiagSnapshot.sanitizeValue(exact))
    }

    @Test
    fun `超预算时丢弃尾部字段并追加 truncated 计数`() {
        val fields = listOf("a" to "x".repeat(20), "b" to "y".repeat(20), "c" to "z".repeat(20))
        // 标记 14B + " a=" 3B + 20B = 37B；预算 60 时第二个字段放不下（37+23+12>60）。
        val line = DiagSnapshot.format(fields, maxBytes = 60)
        assertEquals("[DiagSnapshot] a=${"x".repeat(20)} truncated=2", line)
        assertTrue(line.toByteArray(Charsets.UTF_8).size <= 60)
    }

    @Test
    fun `大字段集硬保证不超过 4096 字节`() {
        val fields = (1..100).map { "k$it" to "v".repeat(180) }
        val line = DiagSnapshot.format(fields)
        val bytes = line.toByteArray(Charsets.UTF_8).size
        assertTrue("4096 上限被击穿：$bytes", bytes <= DiagSnapshot.MAX_BYTES)
        assertTrue("必须带截断计数", line.contains(" truncated="))
        assertTrue("仍以标记开头", line.startsWith(DiagSnapshot.MARKER))
        assertEquals("截断后仍是单行", 1, line.lines().size)
    }

    @Test
    fun `预算小于标记长度时仍不超过预算`() {
        val fields = listOf("a" to "1", "b" to "2")
        for (budget in intArrayOf(1, 5, 14, 20)) {
            val line = DiagSnapshot.format(fields, maxBytes = budget)
            assertTrue("budget=$budget 被击穿：${line.length}", line.length <= budget)
        }
        assertEquals("预算不足时截断后缀不强行追加", "[DiagSnapshot]", DiagSnapshot.format(fields, maxBytes = 24))
    }

    @Test
    fun `环形裁剪只保留最新 20 条`() {
        val names = (1..25).map { "20261228-1200${"%02d".format(it)}-000.txt" }
        val stale = DiagSnapshot.ringPrune(names.shuffled())
        assertEquals(5, stale.size)
        assertEquals("删除的是最旧的 5 条", names.take(5), stale)
        assertTrue("恰好 20 条不删", DiagSnapshot.ringPrune(names.take(20)).isEmpty())
        assertTrue("少于 20 条不删", DiagSnapshot.ringPrune(names.take(3)).isEmpty())
        assertEquals(10, DiagSnapshot.ringPrune(names, keep = 15).size)
    }
}
