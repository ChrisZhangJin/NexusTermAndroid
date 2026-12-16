package com.nexusterm.android.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 编辑框输入上限：超长文本会把底部面板顶出屏幕，到顶就截断并提示一次。 */
private const val MAX_CHARS = 8000

/**
 * 编辑框：用一个普通的原生输入框编辑整条命令，再一次性放到终端里。
 *
 * 直接往终端里打字时，输入法是对着 xterm 的隐藏 textarea 工作的：中文 / 语音输入、联想、
 * 长按移动光标、改中间某个字都不顺手（改字只能靠 ← → 一格格挪）。这里是标准的 Android
 * 输入框，输入法的能力全都能用。
 *
 * - 打开时带上命令行上已经敲了的半句（认得出提示符时），接着改；
 * - 「放到命令行」= 替换当前这行、不执行（和命令历史面板点一条一样）；「执行」= 再按回车；
 * - 认不出提示符（vim 插入模式、REPL、密码提示……）时不去清行（Ctrl+A Ctrl+K 在那里另有
 *   含义），只在光标处插入；
 * - 输入框下面一排是以当前内容开头的历史命令，点一下换成那条；
 * - 前台是 Claude Code / Codex 这类 AI CLI 时（[TerminalHandle.aiCli]）改成写提示词：可以多行
 *   （输入法的回车就是换行），「发送」= 整段括号粘贴进它的输入框再回车，不给 shell 历史建议。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ComposeSheet(handle: TerminalHandle, onDismiss: () -> Unit) {
    val context = LocalContext.current
    // 打开那一刻的输入行：决定预填什么、以及提交时要不要先清行。之后不再跟着变。
    val atPrompt = remember { handle.inputLine }
    val ai = remember { handle.aiCli }
    val start = atPrompt?.text?.trimStart().orEmpty()
    var value by remember { mutableStateOf(TextFieldValue(start, TextRange(start.length))) }
    // 达到上限提示只弹一次；文本降回上限以下后算新的一轮。
    var capToastShown by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    val local = remember { CommandHistory.list(context, handle.historyKey) }
    val suggestions = remember(value.text) {
        if (ai != null) emptyList() else Completion.suggest(value.text, local, handle.remoteHistory, limit = 12)
    }

    fun submit(run: Boolean) {
        val text = value.text
        if (text.isEmpty() && !run) {
            onDismiss()
            return
        }
        if (atPrompt != null) {
            handle.insertCommand(text, run)
        } else {
            if (text.isNotEmpty()) handle.paste(text)
            if (run) handle.sendEnter()
        }
        onDismiss()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 12.dp)
                .heightIn(max = LocalConfiguration.current.screenHeightDp.dp * 0.82f)
                .verticalScroll(rememberScrollState()),
        ) {
            Text(
                when {
                    ai != null -> "写给 ${ai.name}（可多行）"
                    atPrompt != null -> "编辑命令"
                    else -> "输入文字（当前不在 shell 提示符，只在光标处插入）"
                },
                style = MaterialTheme.typography.titleMedium,
            )
            OutlinedTextField(
                value = value,
                onValueChange = { newValue ->
                    if (newValue.text.length > MAX_CHARS) {
                        value = TextFieldValue(newValue.text.take(MAX_CHARS), TextRange(MAX_CHARS))
                        if (!capToastShown) {
                            capToastShown = true
                            Toast.makeText(context, "编辑框最多 8000 字符", Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        if (newValue.text.length < MAX_CHARS) capToastShown = false
                        value = newValue
                    }
                },
                placeholder = { Text("可用输入法、语音输入，长按移动光标（上限 8000 字符）") },
                textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                minLines = if (ai != null) 3 else 1,
                maxLines = if (ai != null) 10 else 6,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Text,
                    // 写提示词时自动纠错 / 联想是帮忙的；敲命令时它只会把 `ls -la` 改坏。
                    autoCorrectEnabled = ai != null,
                    imeAction = if (ai != null) ImeAction.Default else ImeAction.Send,
                ),
                keyboardActions = KeyboardActions(onSend = { submit(run = true) }),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .focusRequester(focus),
            )
            if (suggestions.isNotEmpty()) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                ) {
                    items(suggestions) { cmd ->
                        Text(
                            cmd,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .widthIn(max = 260.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(MaterialTheme.colorScheme.secondaryContainer)
                                .clickable { value = TextFieldValue(cmd, TextRange(cmd.length)) }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            ) {
                TextButton(onClick = { value = TextFieldValue("") }, enabled = value.text.isNotEmpty()) { Text("清空") }
                Spacer(Modifier.weight(1f))
                OutlinedButton(onClick = { submit(run = false) }) {
                    Text(if (atPrompt != null) "放到命令行" else "插入")
                }
                Button(onClick = { submit(run = true) }) { Text(if (ai != null) "发送" else "执行") }
            }
        }
    }
}
