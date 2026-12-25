package com.dilinkauto.server.ui.screen

import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dilinkauto.protocol.TextInput
import com.dilinkauto.server.R
import com.dilinkauto.server.service.CarConnectionService

/**
 * 车机侧文本输入浮层（issue #337 P1、issue #341）。
 *
 * 仅在镜像页可见、手机握手宣告 FEATURE_TEXT_INPUT 且手机回传
 * `TEXT_INPUT_STATE=READY` 时可用；入口按钮已迁入持久导航栏（issue #341：
 * 横屏左侧 rail / 竖屏底栏最左槽位），本组件只负责底部输入条。
 * 展开时显式请求焦点并拉起系统输入法，收起/完成时显式收起输入法；手势或系统
 * 收起键盘后输入条仍在时不自动重新拉起，再次点击输入框由系统重新聚焦弹出。
 * 窄屏（竖屏，<500dp）下输入框占第一行、动作按钮占第二行，避免 5 个按钮把
 * 输入框挤到只剩 2 个字符宽；动作行用 [FlowRow]，放不下时折到下一行防止水平溢出。
 * 宽屏保持单行。本组件不改变触摸代理的命中逻辑：浮层只在自身区域消费点击，
 * 其余区域仍落到下层透明触摸代理。
 */
@OptIn(ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
@Composable
fun CarTextInputOverlay(
    service: CarConnectionService,
    visible: Boolean,
    requested: Boolean,
    onRequestedChange: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val phoneSupported by service.phoneTextInputSupported.collectAsState()
    val textInputState by service.textInputState.collectAsState()

    val entryVisible = textInputEntryVisible(visible, phoneSupported, textInputState)
    val barVisible = textInputBarVisible(visible, entryVisible, requested)
    var draft by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val compactBar = LocalConfiguration.current.screenWidthDp < 500

    // 手机端无 UI IME 激活失败 → 明确提示用户，不静默
    LaunchedEffect(textInputState) {
        if (textInputState == TextInput.STATE_FAILED) {
            Toast.makeText(context, R.string.ime_input_not_ready, Toast.LENGTH_SHORT).show()
        }
    }

    // issue #341：展开时显式 show()（不等隐式焦点副作用），收起/完成时显式 hide()。
    // wasBarVisible 避免初始组合（barVisible=false）误收起首页搜索框等其它输入法的键盘。
    // issue #343 项4：手势/系统收起后状态不变 → NONE，不自动重拉；再次点击输入框重新聚焦弹出。
    var wasBarVisible by remember { mutableStateOf(false) }
    LaunchedEffect(barVisible) {
        when (keyboardActionOnBarVisible(barVisible, wasBarVisible)) {
            KeyboardAction.SHOW -> {
                runCatching { focusRequester.requestFocus() }
                withFrameNanos { }
                keyboardController?.show()
                wasBarVisible = true
            }
            KeyboardAction.HIDE -> {
                keyboardController?.hide()
                wasBarVisible = false
            }
            KeyboardAction.NONE -> Unit
        }
    }
    DisposableEffect(Unit) {
        onDispose { keyboardController?.hide() }
    }

    Box(Modifier.fillMaxSize()) {
        if (barVisible) {
            val notReadyText = stringResource(R.string.ime_input_not_ready)
            val sendDraft = {
                if (canSendText(draft)) {
                    val accepted = service.sendTextCommit(draft)
                    draft = draftAfterSendAccepted(draft, accepted)
                    if (!accepted) {
                        Toast.makeText(context, notReadyText, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            val actions: @Composable () -> Unit = {
                TextInputActionButtons(
                    draft = draft,
                    onSend = sendDraft,
                    onDelete = { service.sendTextDelete(1) },
                    onSearch = { service.sendTextEditorAction(EditorInfo.IME_ACTION_SEARCH) },
                    onDone = {
                        service.sendTextEditorAction(EditorInfo.IME_ACTION_DONE)
                        onRequestedChange(false)
                    },
                    onCollapse = { onRequestedChange(false) }
                )
            }
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .imePadding()
                    .navigationBarsPadding(),
                tonalElevation = 3.dp,
                color = MaterialTheme.colorScheme.surface
            ) {
                if (compactBar) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        TextInputField(
                            draft = draft,
                            onDraftChange = { draft = it },
                            focusRequester = focusRequester,
                            onSend = sendDraft,
                            modifier = Modifier.fillMaxWidth()
                        )
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalArrangement = Arrangement.Center
                        ) {
                            actions()
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextInputField(
                            draft = draft,
                            onDraftChange = { draft = it },
                            focusRequester = focusRequester,
                            onSend = sendDraft,
                            modifier = Modifier.weight(1f)
                        )
                        actions()
                    }
                }
            }
        }
    }
}

@Composable
private fun TextInputField(
    draft: String,
    onDraftChange: (String) -> Unit,
    focusRequester: FocusRequester,
    onSend: () -> Unit,
    modifier: Modifier = Modifier
) {
    OutlinedTextField(
        value = draft,
        onValueChange = onDraftChange,
        modifier = modifier.focusRequester(focusRequester),
        label = {
            Text(
                text = stringResource(R.string.ime_input_hint),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        placeholder = {
            Text(
                text = stringResource(R.string.ime_input_hint),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { onSend() })
    )
}

@Composable
private fun TextInputActionButtons(
    draft: String,
    onSend: () -> Unit,
    onDelete: () -> Unit,
    onSearch: () -> Unit,
    onDone: () -> Unit,
    onCollapse: () -> Unit
) {
    Button(
        onClick = onSend,
        enabled = canSendText(draft),
        modifier = Modifier.padding(start = 4.dp)
    ) {
        Text(stringResource(R.string.ime_send))
    }
    TextButton(onClick = onDelete) {
        Text(stringResource(R.string.ime_delete_phone))
    }
    TextButton(onClick = onSearch) {
        Text(stringResource(R.string.ime_search))
    }
    TextButton(onClick = onDone) {
        Text(stringResource(R.string.ime_done))
    }
    TextButton(onClick = onCollapse) {
        Text(stringResource(R.string.ime_collapse))
    }
}
