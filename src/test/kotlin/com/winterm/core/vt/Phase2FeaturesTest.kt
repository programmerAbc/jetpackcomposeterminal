package com.winterm.core.vt

import com.winterm.core.buffer.MouseTrackingMode
import com.winterm.core.buffer.TerminalBuffer
import com.winterm.render.VectorGlyphs
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.charset.StandardCharsets
import java.util.Base64

class Phase2FeaturesTest {

    @Test
    fun `dec 1049 switches to alternate screen and restores primary screen and cursor`() {
        val buffer = TerminalBuffer(initialCols = 40, initialRows = 5)
        val emulator = TerminalEmulator(buffer)

        emulator.feed("PrimaryLine1\r\nPrimaryLine2")
        val savedRow = buffer.cursor.row
        val savedCol = buffer.cursor.col

        // 进入备用屏（DEC 1049）
        emulator.feed("\u001B[?1049h")
        assertTrue(buffer.isAlternateScreen)
        assertEquals("", buffer.getScreenRow(0).toPlainText())
        emulator.feed("AltTuiContent")
        assertEquals("AltTuiContent", buffer.getScreenRow(0).toPlainText())

        // 退出备用屏，恢复主屏内容与光标
        emulator.feed("\u001B[?1049l")
        assertFalse(buffer.isAlternateScreen)
        assertEquals("PrimaryLine1", buffer.getScreenRow(0).toPlainText())
        assertEquals("PrimaryLine2", buffer.getScreenRow(1).toPlainText())
        assertEquals(savedRow, buffer.cursor.row)
        assertEquals(savedCol, buffer.cursor.col)
    }

    @Test
    fun `dec 2026 synchronized output batches dirty generation until end marker`() {
        val buffer = TerminalBuffer(initialCols = 40, initialRows = 5)
        val emulator = TerminalEmulator(buffer)

        val genBefore = buffer.dirtyGeneration
        emulator.feed("\u001B[?2026hHello Synced Frame")
        assertTrue(buffer.synchronizedOutput)
        assertEquals(genBefore, buffer.dirtyGeneration, "Dirty generation should be held during DEC 2026")

        emulator.feed("\u001B[?2026l")
        assertFalse(buffer.synchronizedOutput)
        assertTrue(buffer.dirtyGeneration > genBefore, "Dirty generation should flush on DEC 2026 end")
        assertEquals("Hello Synced Frame", buffer.getScreenRow(0).toPlainText())
    }

    @Test
    fun `bracketed paste mouse modes osc 8 and osc 52 work properly`() {
        val clipboardItems = mutableListOf<String>()
        val buffer = TerminalBuffer(initialCols = 40, initialRows = 5)
        val emulator = TerminalEmulator(
            buffer = buffer,
            onClipboardWrite = { clipboardItems += it },
        )

        emulator.feed("\u001B[?2004h\u001B[?1002h\u001B[?1006h")
        assertTrue(buffer.bracketedPasteMode)
        assertEquals(MouseTrackingMode.BUTTON_EVENT, buffer.mouseTrackingMode)
        assertTrue(buffer.sgrMouseMode)

        emulator.feed("\u001B]8;;https://github.com/xtermjs/xterm.js\u0007link\u001B]8;;\u0007")
        assertEquals(null, buffer.activeHyperlink)

        val b64 = Base64.getEncoder().encodeToString("你好OSC52".toByteArray(StandardCharsets.UTF_8))
        emulator.feed("\u001B]52;c;$b64\u0007")
        assertEquals(listOf("你好OSC52"), clipboardItems)
    }

    @Test
    fun `reflow rewraps wrapped lines on horizontal resize and tracks cursor`() {
        val buffer = TerminalBuffer(initialCols = 10, initialRows = 4, maxScrollback = 20)
        val emulator = TerminalEmulator(buffer)

        emulator.feed("ABCDEFGHIJ12345")
        assertEquals("ABCDEFGHIJ", buffer.getScreenRow(0).toPlainText())
        assertEquals("12345", buffer.getScreenRow(1).toPlainText())

        // 拉宽到 20 列，软换行应合并回 1 行
        buffer.resize(20, 4)
        assertEquals("ABCDEFGHIJ12345", buffer.getScreenRow(0).toPlainText())
        assertEquals(0, buffer.cursor.row)
        assertEquals(15, buffer.cursor.col)

        // 缩窄到 5 列，应重排为 3 行
        buffer.resize(5, 4)
        assertEquals("ABCDE", buffer.getScreenRow(0).toPlainText())
        assertEquals("FGHIJ", buffer.getScreenRow(1).toPlainText())
        assertEquals("12345", buffer.getScreenRow(2).toPlainText())
    }

    @Test
    fun `findWordBounds selects word across latin and wide characters`() {
        val buffer = TerminalBuffer(initialCols = 30, initialRows = 2)
        val emulator = TerminalEmulator(buffer)

        emulator.feed("git commit -m \"你好世界\"")
        val bounds = buffer.findWordBounds(0, 5) // 'o' in "commit"
        assertEquals(4 to 9, bounds)
        assertEquals("commit", buffer.extractText(0, bounds!!.first, 0, bounds.second))
    }

    @Test
    fun `vector glyphs recognizes box drawing block elements and powerline`() {
        assertTrue(VectorGlyphs.isVectorGlyph(0x2500)) // ─
        assertTrue(VectorGlyphs.isVectorGlyph(0x2588)) // █
        assertTrue(VectorGlyphs.isVectorGlyph(0xE0B0)) // Powerline triangle
        assertFalse(VectorGlyphs.isVectorGlyph('A'.code))
    }
}
