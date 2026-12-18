package com.dilinkauto.server.ui.screen

import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.dilinkauto.protocol.TextInput
import com.dilinkauto.server.R
import com.dilinkauto.server.service.CarConnectionService

/**
 * 车机侧文本输入浮层（issue #337 P1）。
 *
 * 仅在镜像页可见、手机握手宣告 FEATURE_TEXT_INPUT 且手机回传
 * `TEXT_INPUT_STATE=READY` 时露出「输入」按钮；展开后底部输入条把文字 /
 * 删除 / 编辑器动作经由 9639 INPUT 通道发给手机侧无 UI IME。
 * 本组件不改变触摸代理的命中逻辑：浮层只在自身区域消费点击，其余区域
 * 仍落到下层透明触摸代理。
 */
@Composable
fun CarTextInputOverlay(service: CarConnectionService, visible: Boolean) {
    val context = LocalContext.current
    val phoneSupported by service.phoneTextInputSupported.collectAsState()
    val textInputState by service.textInputState.collectAsState()

    val entryVisible = textInputEntryVisible(visible, phoneSupported, textInputState)
    var requested by remember { mutableStateOf(false) }
    val barVisible = textInputBarVisible(visible, entryVisible, requested)
    var draft by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }

    // 离开 APP 页 / 状态掉回未就绪：自动收起输入条
    LaunchedEffect(entryVisible) {
        if (!entryVisible) requested = false
    }

    // 手机端无 UI IME 激活失败 → 明确提示用户，不静默
    LaunchedEffect(textInputState) {
        if (textInputState == TextInput.STATE_FAILED) {
            Toast.makeText(context, R.string.ime_input_not_ready, Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(barVisible) {
        if (barVisible) {
            runCatching { focusRequester.requestFocus() }
        }
    }

    Box(Modifier.fillMaxSize()) {
        if (entryVisible && !barVisible) {
            FilledTonalButton(
                onClick = { requested = true },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(12.dp)
                    .navigationBarsPadding()
            ) {
                Text(stringResource(R.string.ime_input_button))
            }
        }

        if (barVisible) {
            val notReadyText = stringResource(R.string.ime_input_not_ready)
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .imePadding()
                    .navigationBarsPadding(),
                tonalElevation = 3.dp,
                color = MaterialTheme.colorScheme.surface
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(focusRequester),
                        placeholder = { Text(stringResource(R.string.ime_input_hint)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(
                            onSend = {
                                if (canSendText(draft)) {
                                    val accepted = service.sendTextCommit(draft)
                                    draft = draftAfterSendAccepted(draft, accepted)
                                    if (!accepted) {
                                        Toast.makeText(context, notReadyText, Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        )
                    )
                    Button(
                        onClick = {
                            val accepted = service.sendTextCommit(draft)
                            draft = draftAfterSendAccepted(draft, accepted)
                            if (!accepted) {
                                Toast.makeText(context, notReadyText, Toast.LENGTH_SHORT).show()
                            }
                        },
                        enabled = canSendText(draft),
                        modifier = Modifier.padding(start = 4.dp)
                    ) {
                        Text(stringResource(R.string.ime_send))
                    }
                    TextButton(onClick = { service.sendTextDelete(1) }) {
                        Text(stringResource(R.string.ime_delete_phone))
                    }
                    TextButton(onClick = { service.sendTextEditorAction(EditorInfo.IME_ACTION_SEARCH) }) {
                        Text(stringResource(R.string.ime_search))
                    }
                    TextButton(onClick = {
                        service.sendTextEditorAction(EditorInfo.IME_ACTION_DONE)
                        requested = false
                    }) {
                        Text(stringResource(R.string.ime_done))
                    }
                    TextButton(onClick = { requested = false }) {
                        Text(stringResource(R.string.ime_collapse))
                    }
                }
            }
        }
    }
}