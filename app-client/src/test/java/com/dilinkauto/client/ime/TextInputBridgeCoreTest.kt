package com.dilinkauto.client.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 无 UI IME 文本桥纯逻辑单测（issue #337）。
 *
 * 用假的主线程执行器覆盖：未 attach / detach / 主线程超时 / 目标抛异常 / 参数透传。
 */
class TextInputBridgeCoreTest {

    private class FakeTarget(
        var ready: Boolean = true,
        var result: Boolean = true,
        var throwOnCommit: Boolean = false
    ) : TextInputBridgeCore.Target {
        var commits = mutableListOf<String>()
        var deletes = mutableListOf<Int>()
        var actions = mutableListOf<Int>()

        override fun isSessionReady(): Boolean = ready
        override fun commit(text: String): Boolean {
            if (throwOnCommit) throw IllegalStateException("boom")
            commits += text
            return result
        }
        override fun delete(count: Int): Boolean {
            deletes += count
            return result
        }
        override fun action(action: Int): Boolean {
            actions += action
            return result
        }
    }

    private fun directCore(calls: MutableList<Unit> = mutableListOf()) =
        TextInputBridgeCore { block -> calls += Unit; block() }

    @Test
    fun `no service attached returns false for every operation`() {
        val core = directCore()
        assertFalse(core.isAttached())
        assertFalse(core.isReady())
        assertFalse(core.commit("abc"))
        assertFalse(core.delete(1))
        assertFalse(core.action(6))
    }

    @Test
    fun `attached target receives commit delete action and readiness`() {
        val target = FakeTarget(ready = true)
        val core = directCore()
        core.attach(target)

        assertTrue(core.isAttached())
        assertTrue(core.isReady())
        assertTrue(core.commit("中文测试🎉"))
        assertTrue(core.delete(3))
        assertTrue(core.action(6))

        assertEquals(listOf("中文测试🎉"), target.commits)
        assertEquals(listOf(3), target.deletes)
        assertEquals(listOf(6), target.actions)

        target.ready = false
        assertFalse(core.isReady())
    }

    @Test
    fun `false result from target is propagated`() {
        val target = FakeTarget(result = false)
        val core = directCore()
        core.attach(target)

        assertFalse(core.commit("abc"))
        assertFalse(core.delete(1))
        assertFalse(core.action(3))
    }

    @Test
    fun `target exception is swallowed as false`() {
        val target = FakeTarget(throwOnCommit = true)
        val core = directCore()
        core.attach(target)

        assertFalse(core.commit("abc"))
        assertTrue(target.commits.isEmpty())
    }

    @Test
    fun `main thread timeout returns false without touching target`() {
        val target = FakeTarget()
        // 模拟 post 后等待超时：执行器返回 false 且不运行 block
        val core = TextInputBridgeCore { false }
        core.attach(target)

        assertFalse(core.commit("abc"))
        assertFalse(core.delete(2))
        assertFalse(core.action(1))
        assertTrue(target.commits.isEmpty())
        assertTrue(target.deletes.isEmpty())
        assertTrue(target.actions.isEmpty())
    }

    @Test
    fun `dispatcher exception returns false`() {
        val target = FakeTarget()
        val core = TextInputBridgeCore { throw IllegalStateException("handler dead") }
        core.attach(target)

        assertFalse(core.commit("abc"))
    }

    @Test
    fun `detach ignores foreign target and clears own target`() {
        val mine = FakeTarget()
        val foreign = FakeTarget()
        val core = directCore()
        core.attach(mine)

        core.detach(foreign)
        assertTrue("别的实例 detach 不得清掉本服务", core.isAttached())

        core.detach(mine)
        assertFalse(core.isAttached())
        assertFalse(core.commit("abc"))
    }
}
