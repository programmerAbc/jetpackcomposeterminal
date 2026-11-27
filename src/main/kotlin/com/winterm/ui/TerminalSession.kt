package com.winterm.ui

import com.winterm.core.ghostty.GhosttyTerminalEngine
import com.winterm.pty.ConPtyProcess
import com.winterm.pty.PtyConnector
import java.io.Closeable
import java.nio.charset.StandardCharsets

/**
 * 单个终端标签会话：使用官方 libghostty-vt 1.0.2 (Zig 原生 C ABI) 作为终端内核，
 * 搭配 Windows ConPTY 后端与 Skia 自绘引擎。
 */
class TerminalSession(
    initialCols: Int = 120,
    initialRows: Int = 30,
    commandLine: String = ConPtyProcess.defaultShellCommand(),
    workingDirectory: String? = System.getProperty("user.home"),
    private val onTitleChanged: (String) -> Unit = {},
    private val onProcessExit: (Int) -> Unit = {},
) : Closeable {

    private lateinit var pty: PtyConnector

    val engine: GhosttyTerminalEngine = GhosttyTerminalEngine(
        initialCols = initialCols,
        initialRows = initialRows,
        onResponse = { bytes ->
            if (::pty.isInitialized) {
                pty.write(bytes)
            }
        },
        onTitleChanged = onTitleChanged,
    )

    init {
        pty = ConPtyProcess(
            commandLine = commandLine,
            workingDirectory = workingDirectory,
            initialCols = initialCols,
            initialRows = initialRows,
            onDirectOutput = { directBuf, len -> engine.feedDirect(directBuf, 0, len) },
            onExit = onProcessExit,
        )
    }

    fun sendInput(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        engine.resetViewportScroll()
        pty.write(bytes)
    }

    /** 粘贴文本（遵循 libghostty-vt DEC 2004 Bracketed Paste 协议） */
    fun sendPaste(text: String) {
        if (text.isEmpty()) return
        val normalized = text.replace("\r\n", "\r").replace("\n", "\r")
        val payload = if (engine.bracketedPasteMode) {
            val safe = normalized.replace("\u001B[201~", "")
            "\u001B[200~$safe\u001B[201~"
        } else {
            normalized
        }
        sendInput(payload.toByteArray(StandardCharsets.UTF_8))
    }

    /** 发送鼠标事件（优先 SGR 1006，未开启 1006 时自动回退传统 X10/Normal 字节编码） */
    fun sendMouseEvent(buttonCode: Int, col0: Int, row0: Int, pressed: Boolean) {
        val cx = (col0 + 1).coerceAtLeast(1)
        val cy = (row0 + 1).coerceAtLeast(1)
        if (engine.sgrMouseMode) {
            val suffix = if (pressed) 'M' else 'm'
            sendInput("\u001B[<$buttonCode;$cx;$cy$suffix".toByteArray(StandardCharsets.US_ASCII))
        } else if (cx <= 223 && cy <= 223) {
            val cb = (if (pressed) buttonCode else 3) + 32
            val bytes = byteArrayOf(0x1B, '['.code.toByte(), 'M'.code.toByte(), cb.toByte(), (cx + 32).toByte(), (cy + 32).toByte())
            sendInput(bytes)
        }
    }

    fun resize(cols: Int, rows: Int, cellWidthPx: Int = 9, cellHeightPx: Int = 18) {
        val safeCols = cols.coerceAtLeast(2)
        val safeRows = rows.coerceAtLeast(1)
        if (engine.resize(safeCols, safeRows, cellWidthPx, cellHeightPx)) {
            pty.resize(safeCols, safeRows)
        }
    }

    override fun close() {
        pty.close()
        engine.close()
    }
}
