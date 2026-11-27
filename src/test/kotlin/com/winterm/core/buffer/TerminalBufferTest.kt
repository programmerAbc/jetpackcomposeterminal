package com.winterm.core.buffer

import com.winterm.core.model.CellAttr
import com.winterm.core.vt.TerminalEmulator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TerminalBufferTest {

    @Test
    fun `pending wrap avoids premature scroll when writing last cell of screen`() {
        val buffer = TerminalBuffer(initialCols = 5, initialRows = 2, maxScrollback = 10)
        val emulator = TerminalEmulator(buffer)

        // 写满 2 行共 10 个字符：最后 1 格应进入 pendingWrap，不触发滚屏！
        emulator.feed("1234567890")

        assertEquals(0, buffer.scrollbackSize)
        assertEquals("12345", buffer.getScreenRow(0).toPlainText())
        assertEquals("67890", buffer.getScreenRow(1).toPlainText())
        assertTrue(buffer.cursor.pendingWrap)
        assertEquals(1, buffer.cursor.row)
        assertEquals(4, buffer.cursor.col)

        // 再写第 11 个字符 'X' 时才真正换行并滚屏
        emulator.feed("X")
        assertEquals(1, buffer.scrollbackSize)
        assertEquals("12345", buffer.getAbsoluteRow(0)?.toPlainText())
        assertEquals("67890", buffer.getScreenRow(0).toPlainText())
        assertEquals("X", buffer.getScreenRow(1).toPlainText())
        assertFalse(buffer.cursor.pendingWrap)
    }

    @Test
    fun `ring scrollback caps at maxScrollback and preserves newest lines`() {
        val buffer = TerminalBuffer(initialCols = 20, initialRows = 3, maxScrollback = 5)
        val emulator = TerminalEmulator(buffer)

        for (i in 1..12) {
            emulator.feed("line-$i\r\n")
        }

        assertEquals(5, buffer.scrollbackSize)
        // 总共 12 个换行，屏幕底部第 2 行为空行，屏幕 0..1 分别为 line-11, line-12
        assertEquals("line-11", buffer.getScreenRow(0).toPlainText())
        assertEquals("line-12", buffer.getScreenRow(1).toPlainText())
        // Scrollback 中最旧应为 line-6，最新为 line-10
        assertEquals("line-6", buffer.getAbsoluteRow(0)?.toPlainText())
        assertEquals("line-10", buffer.getAbsoluteRow(4)?.toPlainText())
    }

    @Test
    fun `wide character overwrite clears paired half cell cleanly`() {
        val buffer = TerminalBuffer(initialCols = 10, initialRows = 2)
        val emulator = TerminalEmulator(buffer)

        emulator.feed("中文AB")
        val row = buffer.getScreenRow(0)
        assertTrue((row.getAttrs(0) and CellAttr.WIDE_LEAD) != 0)
        assertTrue((row.getAttrs(1) and CellAttr.WIDE_CONTINUATION) != 0)
        assertEquals("中文AB", row.toPlainText())

        // 覆盖“中”的右半格（列 1，1-based 列 2），应自动清空左半格（列 0）
        emulator.feed("\u001B[1;2HX")
        assertEquals(' '.code, row.getCodePoint(0))
        assertEquals(0, row.getAttrs(0) and CellAttr.WIDE_LEAD)
        assertEquals('X'.code, row.getCodePoint(1))
        assertEquals(" X文AB", row.toPlainText())
    }

    @Test
    fun `scroll region restricts scrolling within top and bottom bounds`() {
        val buffer = TerminalBuffer(initialCols = 10, initialRows = 5)
        val emulator = TerminalEmulator(buffer)

        emulator.feed("R0\r\nR1\r\nR2\r\nR3\r\nR4")
        // 设置滚动区为第 2~4 行（1-based: 2;4）
        emulator.feed("\u001B[2;4r\u001B[4;1H\nNEW")

        assertEquals("R0", buffer.getScreenRow(0).toPlainText())
        assertEquals("R2", buffer.getScreenRow(1).toPlainText())
        assertEquals("R3", buffer.getScreenRow(2).toPlainText())
        assertEquals("NEW", buffer.getScreenRow(3).toPlainText())
        assertEquals("R4", buffer.getScreenRow(4).toPlainText())
    }

    @Test
    fun `extractText joins wrapped lines and preserves hard newlines`() {
        val buffer = TerminalBuffer(initialCols = 5, initialRows = 3)
        val emulator = TerminalEmulator(buffer)

        emulator.feed("ABCDEFG\r\nHI")
        val text = buffer.extractText(0, 0, 2, 4)
        assertEquals("ABCDEFG\nHI", text)
    }
}
