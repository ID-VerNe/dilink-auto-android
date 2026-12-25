package com.dilinkauto.client.debug

import android.app.Activity
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File

/**
 * debug 变体专用文本注入验证页（issue #337）。
 *
 * 仅用于真机 E2E：页面只有一个自动获得焦点的 EditText，把当前内容实时写入
 * 应用外部文件目录 `files/test-editor.txt`（UTF-8）并打 logcat（tag `VDTestEditor`）。
 * 车机输入条把文本发到 VD 后，用 `adb shell cat` 该文件即可核对落字结果。
 * release 包不包含本 Activity（位于 `src/debug`，且只有 debug Manifest 注册）。
 */
class TestEditorActivity : Activity() {

    private lateinit var editText: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(pad, pad, pad, pad)
        }
        val title = TextView(this).apply {
            text = "DiLink IME Test Editor"
            textSize = 18f
        }
        editText = EditText(this).apply {
            hint = "点击此处聚焦后由车机输入条注入文本"
            isSingleLine = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    persist(s?.toString().orEmpty())
                }
            })
        }
        root.addView(title)
        root.addView(editText)
        setContentView(root)
        editText.post { requestEditorFocus() }
        Log.i(TAG, "TestEditorActivity created")
    }

    override fun onResume() {
        super.onResume()
        editText.post { requestEditorFocus() }
    }

    private fun requestEditorFocus() {
        editText.requestFocus()
        Log.i(TAG, "requestFocus hasFocus=${editText.hasFocus()}")
    }

    private fun persist(text: String) {
        // 设计 §8.3 的主路径：/sdcard/DiLinkAuto/test-editor.txt（应用持有
        // MANAGE_EXTERNAL_STORAGE，debug 包通常可直写）；不可写时回退到应用外部目录。
        try {
            val dir = File(PRIMARY_DIR)
            dir.mkdirs()
            File(dir, OUTPUT_NAME).writeText(text, Charsets.UTF_8)
        } catch (e: Exception) {
            Log.w(TAG, "persist primary failed: ${e.message}")
            try {
                val dir = getExternalFilesDir(null) ?: filesDir
                File(dir, OUTPUT_NAME).writeText(text, Charsets.UTF_8)
            } catch (e2: Exception) {
                Log.w(TAG, "persist fallback failed: ${e2.message}")
            }
        }
        Log.i(TAG, "TEXT=$text")
    }

    companion object {
        private const val TAG = "VDTestEditor"
        const val PRIMARY_DIR = "/sdcard/DiLinkAuto"
        const val OUTPUT_NAME = "test-editor.txt"
    }
}
