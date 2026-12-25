package com.dilinkauto.client.ime

import android.inputmethodservice.InputMethodService
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import com.dilinkauto.client.FileLog

/**
 * 手机端无 UI 输入法（issue #337）。
 *
 * 只提供 `InputConnection`，不创建任何输入视图、不进入全屏提取模式、不弹出键盘：
 *  - 车机输入条把最终文本经 9639 → vd-server → 19647 送到 [TextInputBridge]，
 *    再由这里 `commitText` / `deleteSurroundingText` / `performEditorAction` 直填 VD 内聚焦的编辑框；
 *  - 系统输入法（百度/Flyme/Gboard 等）在 VD 会话期间被 vd-server 切到本服务，
 *    断开时 `DisplayPowerController.restoreIme()` / `PhoneDisplayRestorer` 恢复原值。
 *
 * 行为已在 2026-12-18 三机探针复测（Meizu 20 / Redmi / MI 9）验证：
 * `onCreateInputView() = null` + `onEvaluateInputViewShown() = false` 时
 * 仍能绑定 VD 内 EditText 并 `commitText` 中文落字。
 */
class HeadlessImeService : InputMethodService(), TextInputBridgeCore.Target {

    override fun onCreate() {
        super.onCreate()
        TextInputBridge.attach(this)
        FileLog.i(TAG, "HeadlessImeService onCreate")
    }

    override fun onDestroy() {
        TextInputBridge.detach(this)
        FileLog.i(TAG, "HeadlessImeService onDestroy")
        super.onDestroy()
    }

    override fun onCreateInputView(): View? = null

    override fun onCreateCandidatesView(): View? = null

    override fun onEvaluateInputViewShown(): Boolean {
        super.onEvaluateInputViewShown()
        return false
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        FileLog.i(TAG, "onStartInput inputType=${attribute?.inputType} restarting=$restarting")
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        FileLog.i(TAG, "onStartInputView")
    }

    override fun onFinishInput() {
        FileLog.i(TAG, "onFinishInput")
        super.onFinishInput()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        FileLog.i(TAG, "onKeyDown $keyCode")
        return super.onKeyDown(keyCode, event)
    }

    override fun isSessionReady(): Boolean = currentInputConnection != null

    override fun commit(text: String): Boolean {
        val ic = currentInputConnection ?: return false
        return try {
            val ok = ic.commitText(text, 1)
            FileLog.i(TAG, "commitText len=${text.length} ok=$ok")
            ok
        } catch (e: Exception) {
            FileLog.w(TAG, "commitText failed: ${e.javaClass.simpleName}: ${e.message}")
            false
        }
    }

    override fun delete(count: Int): Boolean {
        val ic = currentInputConnection ?: return false
        return try {
            val ok = ic.deleteSurroundingText(count, 0)
            FileLog.i(TAG, "deleteSurroundingText count=$count ok=$ok")
            ok
        } catch (e: Exception) {
            FileLog.w(TAG, "deleteSurroundingText failed: ${e.javaClass.simpleName}: ${e.message}")
            false
        }
    }

    override fun action(action: Int): Boolean {
        val ic = currentInputConnection ?: return false
        return try {
            val ok = ic.performEditorAction(action)
            FileLog.i(TAG, "performEditorAction action=$action ok=$ok")
            ok
        } catch (e: Exception) {
            FileLog.w(TAG, "performEditorAction failed: ${e.javaClass.simpleName}: ${e.message}")
            false
        }
    }

    companion object {
        private const val TAG = "HeadlessIme"
    }
}
