package com.winterm.input

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.input.BackspaceCommand
import androidx.compose.ui.text.input.CommitTextCommand
import androidx.compose.ui.text.input.DeleteSurroundingTextCommand
import androidx.compose.ui.text.input.EditCommand
import androidx.compose.ui.text.input.FinishComposingTextCommand
import androidx.compose.ui.text.input.ImeOptions
import androidx.compose.ui.text.input.SetComposingRegionCommand
import androidx.compose.ui.text.input.SetComposingTextCommand
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TextInputService
import androidx.compose.ui.text.input.TextInputSession

/**
 * 终端 IME 控制器：对接 Compose Desktop 底层 SkiaLayer 的 AWT InputMethodRequests。
 * - 通过 [updateCursorRect] 实时向 Windows IMM32/TSF 上报光标像素矩形，实现候选框精准跟随；
 * - 捕获拼音/五笔等组合态（Preedit）交由 TerminalRenderer 在光标处内联绘制；
 * - 捕获上屏文本（CommitText）直接发送至 ConPTY，并清空预编辑态。
 */
@Suppress("DEPRECATION")
class ImeHandler(
    private val textInputService: TextInputService?,
    private val onCommitText: (String) -> Unit,
    private val onPreeditChanged: (String) -> Unit,
) {
    private var session: TextInputSession? = null

    var preeditText: String = ""
        private set

    val isComposing: Boolean
        get() = preeditText.isNotEmpty()

    fun start() {
        if (session != null || textInputService == null) return
        session = textInputService.startInput(
            value = TextFieldValue(""),
            imeOptions = ImeOptions.Default,
            onEditCommand = ::handleEditCommands,
            onImeActionPerformed = {},
        )
    }

    fun stop() {
        session?.let { s ->
            textInputService?.stopInput(s)
        }
        session = null
        if (preeditText.isNotEmpty()) {
            preeditText = ""
            onPreeditChanged("")
        }
    }

    /** 上报光标在 Compose 视图内的物理像素矩形，驱动 Windows 输入法候选框贴合光标下方 */
    fun updateCursorRect(rectInWindowPx: Rect) {
        session?.notifyFocusedRect(rectInWindowPx)
    }

    private fun handleEditCommands(commands: List<EditCommand>) {
        var changed = false
        for (cmd in commands) {
            when (cmd) {
                is SetComposingTextCommand -> {
                    if (preeditText != cmd.text) {
                        preeditText = cmd.text
                        changed = true
                    }
                }
                is CommitTextCommand -> {
                    val committed = cmd.text
                    if (preeditText.isNotEmpty()) {
                        preeditText = ""
                        changed = true
                    }
                    if (committed.isNotEmpty()) {
                        onCommitText(committed)
                    }
                }
                is FinishComposingTextCommand -> {
                    if (preeditText.isNotEmpty()) {
                        val toCommit = preeditText
                        preeditText = ""
                        changed = true
                        onCommitText(toCommit)
                    }
                }
                is BackspaceCommand, is DeleteSurroundingTextCommand -> {
                    if (preeditText.isNotEmpty()) {
                        preeditText = preeditText.dropLast(1)
                        changed = true
                    }
                }
                is SetComposingRegionCommand -> Unit
                else -> Unit
            }
        }
        if (changed) {
            onPreeditChanged(preeditText)
            session?.updateState(null, TextFieldValue(preeditText))
        }
    }
}
