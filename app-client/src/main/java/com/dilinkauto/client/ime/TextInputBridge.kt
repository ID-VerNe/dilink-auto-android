package com.dilinkauto.client.ime

import android.os.Handler
import android.os.Looper
import com.dilinkauto.client.FileLog
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 手机端无 UI IME 文本桥单例（issue #337）。
 *
 * [HeadlessImeService] 在 `onCreate` 里 [attach]、`onDestroy` 里 [detach]；
 * [com.dilinkauto.client.display.VirtualDisplayClient] 的 19647 文本回调在 IO 线程调用
 * [commit]/[delete]/[action]，这里把 `InputConnection` 操作切到主线程同步执行并等待结果
 * （上限 [CALL_TIMEOUT_MS]；超时/无服务/无焦点一律返回 false，由上层回
 * `ControlMsg.TEXT_INPUT_STATE(FAILED)` 让车机提示先点输入框）。
 */
object TextInputBridge {
    private const val TAG = "TextInputBridge"
    const val CALL_TIMEOUT_MS = 800L

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }

    private val core: TextInputBridgeCore by lazy {
        TextInputBridgeCore { block -> runOnMain(block) }
    }

    fun attach(service: HeadlessImeService) {
        core.attach(service)
    }

    fun detach(service: HeadlessImeService) {
        core.detach(service)
    }

    fun isReady(): Boolean = core.isReady()

    fun commit(text: String): Boolean = core.commit(text)

    fun delete(count: Int): Boolean = core.delete(count)

    fun action(action: Int): Boolean = core.action(action)

    private fun runOnMain(block: () -> Boolean): Boolean {
        val mainLooper = Looper.getMainLooper()
        if (Looper.myLooper() == mainLooper) return block()
        val latch = CountDownLatch(1)
        val posted = mainHandler.post {
            try {
                block()
            } finally {
                latch.countDown()
            }
        }
        if (!posted) {
            FileLog.w(TAG, "main handler rejected text bridge task")
            return false
        }
        return try {
            val done = latch.await(CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            if (!done) FileLog.w(TAG, "text bridge main-thread wait timed out (${CALL_TIMEOUT_MS}ms)")
            done
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }
}
