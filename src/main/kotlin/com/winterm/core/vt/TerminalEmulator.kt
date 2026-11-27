package com.winterm.core.vt

import com.winterm.core.buffer.MouseTrackingMode
import com.winterm.core.buffer.TerminalBuffer
import com.winterm.core.model.CellAttr
import com.winterm.core.model.CursorShape
import com.winterm.core.model.PenStyle
import com.winterm.core.model.TerminalColor
import java.nio.charset.StandardCharsets
import java.util.Base64
import kotlin.concurrent.withLock

/**
 * 终端协议仿真器：将 VT500 状态机解析结果应用到 [TerminalBuffer]，
 * 并通过 [onResponse] 回调向 PTY 发送设备查询应答（如 DSR `CSI 6 n`、DA1 `CSI c`）。
 */
class TerminalEmulator(
    val buffer: TerminalBuffer,
    private val onResponse: (ByteArray) -> Unit = {},
    private val onTitleChanged: (String) -> Unit = {},
    private val onClipboardWrite: (String) -> Unit = {},
    private val defaultForegroundProvider: () -> Int = { 0xFFABB2BF.toInt() },
    private val defaultBackgroundProvider: () -> Int = { 0xFF1E2127.toInt() },
) : VtHandler {

    private val parser = VtParser(this)

    /** 批量喂入来自 PTY 的原始字节流（单次加锁处理整个 chunk，避免逐字节锁竞争） */
    fun feed(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset) {
        if (length <= 0) return
        buffer.lock.withLock {
            parser.feed(bytes, offset, length)
        }
    }

    fun feed(text: String) {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        feed(bytes, 0, bytes.size)
    }

    override fun print(codePoint: Int) {
        buffer.putCodePoint(codePoint)
    }

    override fun execute(c0Byte: Int) {
        when (c0Byte) {
            0x07 -> { /* BEL: 暂静默，Phase 3 可扩展视觉响铃 */ }
            0x08 -> buffer.backspace()
            0x09 -> buffer.tab()
            0x0A, 0x0B, 0x0C -> buffer.lineFeed()
            0x0D -> buffer.carriageReturn()
        }
    }

    override fun escDispatch(intermediates: Int, intermediateCount: Int, finalByte: Int) {
        if (intermediateCount == 0) {
            when (finalByte) {
                '7'.code -> buffer.saveCursor()      // DECSC
                '8'.code -> buffer.restoreCursor()   // DECRC
                'D'.code -> buffer.lineFeed()        // IND
                'E'.code -> {                        // NEL
                    buffer.carriageReturn()
                    buffer.lineFeed()
                }
                'M'.code -> buffer.reverseIndex()    // RI
                'c'.code -> {                        // RIS (Full Reset)
                    buffer.reset()
                    parser.reset()
                }
            }
        }
    }

    override fun csiDispatch(
        privateMarker: Int,
        params: IntArray,
        paramCount: Int,
        intermediates: Int,
        intermediateCount: Int,
        finalByte: Int,
        subparamMask: Int,
    ) {
        fun param(index: Int, defaultVal: Int): Int {
            if (index >= paramCount) return defaultVal
            val v = params[index]
            return if (v == 0) defaultVal else v
        }

        // DEC 私有模式：CSI ? Pm h / l
        if (privateMarker == '?'.code && intermediateCount == 0) {
            when (finalByte) {
                'h'.code -> handleDecPrivateMode(params, paramCount, enabled = true)
                'l'.code -> handleDecPrivateMode(params, paramCount, enabled = false)
            }
            return
        }

        // DA2 (Secondary Device Attributes): CSI > c / CSI > 0 c
        if (privateMarker == '>'.code && intermediateCount == 0 && finalByte == 'c'.code) {
            if (paramCount == 0 || params[0] == 0) {
                sendResponse("\u001B[>0;276;0c")
            }
            return
        }

        // DECSCUSR 光标形状：CSI Ps SP q
        if (privateMarker == 0 && intermediateCount == 1 && (intermediates and 0xFF) == ' '.code && finalByte == 'q'.code) {
            when (param(0, 0)) {
                0, 1, 2 -> buffer.cursor.shape = CursorShape.BLOCK
                3, 4 -> buffer.cursor.shape = CursorShape.UNDERLINE
                5, 6 -> buffer.cursor.shape = CursorShape.BAR
            }
            return
        }

        if (privateMarker != 0 || intermediateCount != 0) return

        when (finalByte) {
            '@'.code -> buffer.insertChars(param(0, 1))                // ICH
            'A'.code -> buffer.moveCursorUp(param(0, 1))               // CUU
            'B'.code -> buffer.moveCursorDown(param(0, 1))             // CUD
            'C'.code -> buffer.moveCursorForward(param(0, 1))          // CUF
            'D'.code -> buffer.moveCursorBackward(param(0, 1))         // CUB
            'E'.code -> {                                              // CNL
                buffer.moveCursorDown(param(0, 1))
                buffer.carriageReturn()
            }
            'F'.code -> {                                              // CPL
                buffer.moveCursorUp(param(0, 1))
                buffer.carriageReturn()
            }
            'G'.code -> buffer.setCursorCol(param(0, 1))               // CHA
            'H'.code, 'f'.code -> {                                    // CUP / HVP
                val row = param(0, 1)
                val col = param(1, 1)
                buffer.setCursorPosition(row, col)
            }
            'J'.code -> buffer.eraseInDisplay(if (paramCount > 0) params[0] else 0) // ED
            'K'.code -> buffer.eraseInLine(if (paramCount > 0) params[0] else 0)    // EL
            'L'.code -> buffer.insertLines(param(0, 1))                // IL
            'M'.code -> buffer.deleteLines(param(0, 1))                // DL
            'P'.code -> buffer.deleteChars(param(0, 1))                // DCH
            'S'.code -> buffer.scrollUp(param(0, 1))                   // SU
            'T'.code -> buffer.scrollDown(param(0, 1))                 // SD
            'X'.code -> buffer.eraseChars(param(0, 1))                 // ECH
            'c'.code -> {                                              // DA1 (Primary Device Attributes)
                if (paramCount == 0 || params[0] == 0) {
                    sendResponse("\u001B[?62;4c")
                }
            }
            'd'.code -> buffer.setCursorRow(param(0, 1))               // VPA
            'm'.code -> handleSgr(params, paramCount, subparamMask)    // SGR
            'n'.code -> handleDsr(if (paramCount > 0) params[0] else 0) // DSR
            'r'.code -> {                                              // DECSTBM
                val top = param(0, 1)
                val bottom = if (paramCount >= 2 && params[1] > 0) params[1] else buffer.rows
                buffer.setScrollRegion(top, bottom)
            }
            's'.code -> buffer.saveCursor()                            // SCOSC
            'u'.code -> buffer.restoreCursor()                         // SCORC
        }
    }

    private fun handleDecPrivateMode(params: IntArray, paramCount: Int, enabled: Boolean) {
        for (i in 0 until paramCount) {
            when (params[i]) {
                1 -> buffer.applicationCursorKeys = enabled // DECCKM
                6 -> {                                      // DECOM
                    buffer.originMode = enabled
                    buffer.setCursorPosition(1, 1)
                }
                7 -> buffer.autoWrapMode = enabled          // DECAWM
                25 -> buffer.cursor.visible = enabled       // DECTCEM
                47, 1047 -> {                               // Alternate Screen (不保存光标)
                    if (enabled) buffer.enterAlternateScreen(saveCursorAndClear = false)
                    else buffer.exitAlternateScreen(restoreCursor = false)
                }
                1000 -> buffer.mouseTrackingMode = if (enabled) MouseTrackingMode.NORMAL else MouseTrackingMode.NONE
                1002 -> buffer.mouseTrackingMode = if (enabled) MouseTrackingMode.BUTTON_EVENT else MouseTrackingMode.NONE
                1003 -> buffer.mouseTrackingMode = if (enabled) MouseTrackingMode.ANY_EVENT else MouseTrackingMode.NONE
                1006 -> buffer.sgrMouseMode = enabled       // SGR 1006 鼠标坐标扩展
                1049 -> {                                   // Alternate Screen + 保存/恢复光标
                    if (enabled) buffer.enterAlternateScreen(saveCursorAndClear = true)
                    else buffer.exitAlternateScreen(restoreCursor = true)
                }
                2004 -> buffer.bracketedPasteMode = enabled // Bracketed Paste
                2026 -> buffer.setSynchronizedOutput(enabled) // Synchronized Output (防 TUI 闪烁)
            }
        }
    }

    private fun handleDsr(mode: Int) {
        when (mode) {
            5 -> sendResponse("\u001B[0n") // Terminal OK
            6 -> {                         // CPR (Cursor Position Report): 1-based row;col
                val row1 = buffer.cursor.row + 1
                val col1 = buffer.cursor.col + 1
                sendResponse("\u001B[$row1;${col1}R")
            }
        }
    }

    private fun sendResponse(response: String) {
        onResponse(response.toByteArray(StandardCharsets.US_ASCII))
    }

    private fun handleSgr(params: IntArray, paramCount: Int, subparamMask: Int) {
        if (paramCount == 0) {
            buffer.pen = PenStyle.DEFAULT
            return
        }
        var fg = buffer.pen.fg
        var bg = buffer.pen.bg
        var attrs = buffer.pen.attrs

        var i = 0
        while (i < paramCount) {
            when (val code = params[i]) {
                0 -> {
                    fg = TerminalColor.DEFAULT
                    bg = TerminalColor.DEFAULT
                    attrs = CellAttr.NONE
                }
                1 -> attrs = attrs or CellAttr.BOLD
                2 -> attrs = attrs or CellAttr.DIM
                3 -> attrs = attrs or CellAttr.ITALIC
                4 -> {
                    // 支持冒号子参数：4:0 无下划线, 4:1 单线, 4:2 双线, 4:3 波浪线, 4:4/4:5 点虚线
                    if (i + 1 < paramCount && (subparamMask and (1 shl (i + 1))) != 0) {
                        val sub = params[++i]
                        attrs = attrs and (CellAttr.UNDERLINE or CellAttr.CURLY_UNDERLINE).inv()
                        when (sub) {
                            0 -> Unit
                            3 -> attrs = attrs or CellAttr.CURLY_UNDERLINE
                            else -> attrs = attrs or CellAttr.UNDERLINE
                        }
                    } else {
                        attrs = (attrs and CellAttr.CURLY_UNDERLINE.inv()) or CellAttr.UNDERLINE
                    }
                }
                7 -> attrs = attrs or CellAttr.INVERSE
                8 -> attrs = attrs or CellAttr.HIDDEN
                9 -> attrs = attrs or CellAttr.STRIKETHROUGH
                21 -> attrs = attrs or CellAttr.UNDERLINE
                22 -> attrs = attrs and (CellAttr.BOLD or CellAttr.DIM).inv()
                23 -> attrs = attrs and CellAttr.ITALIC.inv()
                24 -> attrs = attrs and (CellAttr.UNDERLINE or CellAttr.CURLY_UNDERLINE).inv()
                27 -> attrs = attrs and CellAttr.INVERSE.inv()
                28 -> attrs = attrs and CellAttr.HIDDEN.inv()
                29 -> attrs = attrs and CellAttr.STRIKETHROUGH.inv()
                in 30..37 -> fg = TerminalColor.indexed(code - 30)
                38 -> {
                    val consumed = parseExtendedColor(params, paramCount, i) { fg = it }
                    i += consumed
                }
                39 -> fg = TerminalColor.DEFAULT
                in 40..47 -> bg = TerminalColor.indexed(code - 40)
                48 -> {
                    val consumed = parseExtendedColor(params, paramCount, i) { bg = it }
                    i += consumed
                }
                49 -> bg = TerminalColor.DEFAULT
                in 90..97 -> fg = TerminalColor.indexed(code - 90 + 8)
                in 100..107 -> bg = TerminalColor.indexed(code - 100 + 8)
            }
            i++
        }
        buffer.pen = PenStyle(fg = fg, bg = bg, attrs = attrs)
    }

    /** 解析 SGR 38/48 扩展色（支持 5;idx 256色 与 2;r;g;b 真彩色） */
    private inline fun parseExtendedColor(
        params: IntArray,
        paramCount: Int,
        index: Int,
        onColor: (TerminalColor) -> Unit,
    ): Int {
        if (index + 1 >= paramCount) return 0
        return when (params[index + 1]) {
            5 -> {
                if (index + 2 < paramCount) {
                    onColor(TerminalColor.indexed(params[index + 2]))
                    2
                } else {
                    1
                }
            }
            2 -> {
                if (index + 4 < paramCount) {
                    onColor(TerminalColor.rgb(params[index + 2], params[index + 3], params[index + 4]))
                    4
                } else {
                    1
                }
            }
            else -> 0
        }
    }

    override fun oscDispatch(command: Int, payload: String) {
        when (command) {
            0, 2 -> {
                buffer.windowTitle = payload
                onTitleChanged(payload)
            }
            8 -> {
                // OSC 8 ; params ; uri
                val sep = payload.indexOf(';')
                val uri = if (sep >= 0) payload.substring(sep + 1) else ""
                buffer.activeHyperlink = uri.ifEmpty { null }
            }
            10 -> {
                // OSC 10 ; ? 查询默认前景色（用于 CLI 自动适配主题）
                if (payload == "?") {
                    sendResponse("\u001B]10;${formatXtermRgb(defaultForegroundProvider())}\u001B\\")
                }
            }
            11 -> {
                // OSC 11 ; ? 查询默认背景色（Claude Code / Neovim / bat 用来自动检测深浅色主题）
                if (payload == "?") {
                    sendResponse("\u001B]11;${formatXtermRgb(defaultBackgroundProvider())}\u001B\\")
                }
            }
            52 -> {
                // OSC 52 ; Pc ; base64（仅允许写入，过滤读取查询 '?' 防止剪贴板泄露）
                val sep = payload.indexOf(';')
                if (sep >= 0) {
                    val data = payload.substring(sep + 1)
                    if (data.isNotEmpty() && data != "?" && data.length <= 1_048_576) {
                        try {
                            val decoded = String(Base64.getDecoder().decode(data), StandardCharsets.UTF_8)
                            onClipboardWrite(decoded)
                        } catch (_: IllegalArgumentException) {
                            // 忽略非法 Base64
                        }
                    }
                }
            }
        }
    }

    private fun formatXtermRgb(argb: Int): String {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        return "rgb:%02x%02x/%02x%02x/%02x%02x".format(r, r, g, g, b, b)
    }
}
