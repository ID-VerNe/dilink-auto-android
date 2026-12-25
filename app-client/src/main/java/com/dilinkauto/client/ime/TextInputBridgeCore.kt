package com.dilinkauto.client.ime

/**
 * 无 UI IME 文本桥的纯逻辑核心（issue #337）。
 *
 * 与 Android 解耦：生产由 [TextInputBridge] 注入「切到主线程同步执行」的实现，
 * JVM 单测注入假执行器即可覆盖 attach/detach/超时/异常路径。
 *
 * 线程模型：`VdLifecycle` relay 在 IO 线程收到 19647 文本帧 → 回调进这里 →
 * `runOnMain` 把真正的 `InputConnection` 调用切到主线程（InputMethodService 要求）。
 */
class TextInputBridgeCore(
    private val runOnMain: (() -> Boolean) -> Boolean
) {
    /** 真正的文本注入目标（生产为 [HeadlessImeService]）。 */
    interface Target {
        /** 当前是否有可注入的 InputConnection（编辑框已聚焦）。 */
        fun isSessionReady(): Boolean
        fun commit(text: String): Boolean
        fun delete(count: Int): Boolean
        fun action(action: Int): Boolean
    }

    @Volatile
    private var target: Target? = null

    fun attach(target: Target) {
        this.target = target
    }

    fun detach(target: Target) {
        if (this.target === target) this.target = null
    }

    fun isAttached(): Boolean = target != null

    fun isReady(): Boolean = target?.isSessionReady() == true

    fun commit(text: String): Boolean = invoke { it.commit(text) }

    fun delete(count: Int): Boolean = invoke { it.delete(count) }

    fun action(action: Int): Boolean = invoke { it.action(action) }

    private fun invoke(block: (Target) -> Boolean): Boolean {
        var result = false
        val completed = try {
            runOnMain {
                val t = target ?: return@runOnMain false
                result = try {
                    block(t)
                } catch (_: Exception) {
                    false
                }
                true
            }
        } catch (_: Exception) {
            false
        }
        return completed && result
    }
}
