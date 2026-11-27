package com.winterm.input

import java.awt.event.KeyEvent as AwtKeyEvent
import java.nio.charset.StandardCharsets

/**
 * 键盘事件 → VT / XTerm 控制序列编码器。
 * 区分 `KEY_PRESSED`（功能键、方向键、Ctrl/Alt 组合键）与 `KEY_TYPED`（普通可打印字符/Unicode），
 * 并根据 `applicationCursorKeys`（DECCKM）切换方向键序列。
 */
object KeyEncoder {

    fun encode(awtEvent: AwtKeyEvent, applicationCursorKeys: Boolean): ByteArray? {
        return when (awtEvent.id) {
            AwtKeyEvent.KEY_PRESSED -> encodeKeyPressed(awtEvent, applicationCursorKeys)
            AwtKeyEvent.KEY_TYPED -> encodeKeyTyped(awtEvent)
            else -> null
        }
    }

    private fun encodeKeyPressed(e: AwtKeyEvent, appCursor: Boolean): ByteArray? {
        val ctrl = e.isControlDown
        val alt = e.isAltDown
        val shift = e.isShiftDown
        val mod = xtermModifier(shift, alt, ctrl)

        // Ctrl+Shift+C / V 留给剪贴板快捷键，不发送给 PTY
        if (ctrl && shift && (e.keyCode == AwtKeyEvent.VK_C || e.keyCode == AwtKeyEvent.VK_V)) {
            return null
        }

        // Ctrl+A .. Ctrl+Z -> 0x01 .. 0x1A
        if (ctrl && !alt && e.keyCode in AwtKeyEvent.VK_A..AwtKeyEvent.VK_Z) {
            val code = (e.keyCode - AwtKeyEvent.VK_A) + 1
            return byteArrayOf(code.toByte())
        }
        if (ctrl && !alt) {
            when (e.keyCode) {
                AwtKeyEvent.VK_OPEN_BRACKET -> return byteArrayOf(0x1B) // Ctrl+[
                AwtKeyEvent.VK_BACK_SLASH -> return byteArrayOf(0x1C)   // Ctrl+\
                AwtKeyEvent.VK_CLOSE_BRACKET -> return byteArrayOf(0x1D)// Ctrl+]
                AwtKeyEvent.VK_SPACE -> return byteArrayOf(0x00)        // Ctrl+Space
            }
        }

        val seq: String? = when (e.keyCode) {
            AwtKeyEvent.VK_ENTER -> when {
                alt -> "\u001B\r"
                shift -> "\u001B[13;2u" // Kitty/CSI-u Shift+Enter（Claude Code / 现代 TUI 换行）
                else -> "\r"
            }
            AwtKeyEvent.VK_BACK_SPACE -> when {
                alt -> "\u001B\u007F"
                ctrl -> "\u0008"
                else -> "\u007F"
            }
            AwtKeyEvent.VK_TAB -> if (shift) "\u001B[Z" else "\t"
            AwtKeyEvent.VK_ESCAPE -> "\u001B"

            AwtKeyEvent.VK_UP -> cursorSeq('A', appCursor, mod)
            AwtKeyEvent.VK_DOWN -> cursorSeq('B', appCursor, mod)
            AwtKeyEvent.VK_RIGHT -> cursorSeq('C', appCursor, mod)
            AwtKeyEvent.VK_LEFT -> cursorSeq('D', appCursor, mod)

            AwtKeyEvent.VK_HOME -> cursorSeq('H', appCursor, mod)
            AwtKeyEvent.VK_END -> cursorSeq('F', appCursor, mod)

            AwtKeyEvent.VK_INSERT -> tildeSeq(2, mod)
            AwtKeyEvent.VK_DELETE -> tildeSeq(3, mod)
            AwtKeyEvent.VK_PAGE_UP -> tildeSeq(5, mod)
            AwtKeyEvent.VK_PAGE_DOWN -> tildeSeq(6, mod)

            AwtKeyEvent.VK_F1 -> ss3OrCsiSeq('P', mod)
            AwtKeyEvent.VK_F2 -> ss3OrCsiSeq('Q', mod)
            AwtKeyEvent.VK_F3 -> ss3OrCsiSeq('R', mod)
            AwtKeyEvent.VK_F4 -> ss3OrCsiSeq('S', mod)
            AwtKeyEvent.VK_F5 -> tildeSeq(15, mod)
            AwtKeyEvent.VK_F6 -> tildeSeq(17, mod)
            AwtKeyEvent.VK_F7 -> tildeSeq(18, mod)
            AwtKeyEvent.VK_F8 -> tildeSeq(19, mod)
            AwtKeyEvent.VK_F9 -> tildeSeq(20, mod)
            AwtKeyEvent.VK_F10 -> tildeSeq(21, mod)
            AwtKeyEvent.VK_F11 -> tildeSeq(23, mod)
            AwtKeyEvent.VK_F12 -> tildeSeq(24, mod)
            else -> null
        }

        return seq?.toByteArray(StandardCharsets.US_ASCII)
    }

    private fun encodeKeyTyped(e: AwtKeyEvent): ByteArray? {
        if (e.isControlDown || e.isMetaDown) return null
        val ch = e.keyChar
        if (ch == AwtKeyEvent.CHAR_UNDEFINED) return null
        // 控制字符已在 KEY_PRESSED 处理，避免回车/退格/Tab/Esc 重复发送
        if (ch.code < 0x20 || ch.code == 0x7F) return null

        val str = if (e.isAltDown) "\u001B$ch" else ch.toString()
        return str.toByteArray(StandardCharsets.UTF_8)
    }

    private fun xtermModifier(shift: Boolean, alt: Boolean, ctrl: Boolean): Int {
        var m = 1
        if (shift) m += 1
        if (alt) m += 2
        if (ctrl) m += 4
        return m
    }

    private fun cursorSeq(finalChar: Char, appCursor: Boolean, mod: Int): String {
        if (mod > 1) return "\u001B[1;$mod$finalChar"
        return if (appCursor) "\u001BO$finalChar" else "\u001B[$finalChar"
    }

    private fun ss3OrCsiSeq(finalChar: Char, mod: Int): String {
        return if (mod > 1) "\u001B[1;$mod$finalChar" else "\u001BO$finalChar"
    }

    private fun tildeSeq(code: Int, mod: Int): String {
        return if (mod > 1) "\u001B[$code;$mod~" else "\u001B[$code~"
    }
}
