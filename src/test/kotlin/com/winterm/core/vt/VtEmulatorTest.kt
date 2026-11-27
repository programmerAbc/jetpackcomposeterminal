package com.winterm.core.vt

import com.winterm.core.buffer.TerminalBuffer
import com.winterm.core.model.CellAttr
import com.winterm.core.model.TerminalColor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.charset.StandardCharsets

class VtEmulatorTest {

    @Test
    fun `utf8 multi-byte characters decode accurately across arbitrary chunk boundaries`() {
        val buffer = TerminalBuffer(initialCols = 40, initialRows = 5)
        val emulator = TerminalEmulator(buffer)

        val text = "Hello 中文终端 🚀!"
        val raw = text.toByteArray(StandardCharsets.UTF_8)
        // 逐字节喂入，模拟最极端的管道拆包场景
        for (b in raw) {
            emulator.feed(byteArrayOf(b))
        }

        assertEquals(text, buffer.getScreenRow(0).toPlainText())
    }

    @Test
    fun `sgr supports 16 colors 256 colors truecolor and style flags`() {
        val buffer = TerminalBuffer(initialCols = 40, initialRows = 5)
        val emulator = TerminalEmulator(buffer)

        emulator.feed("\u001B[1;3;4;7;38;2;18;52;86;48;5;208mA\u001B[0mB")

        val row = buffer.getScreenRow(0)
        assertEquals('A'.code, row.getCodePoint(0))
        assertEquals(TerminalColor.rgb(18, 52, 86), row.getFg(0))
        assertEquals(TerminalColor.indexed(208), row.getBg(0))
        val attrsA = row.getAttrs(0)
        assertTrue((attrsA and CellAttr.BOLD) != 0)
        assertTrue((attrsA and CellAttr.ITALIC) != 0)
        assertTrue((attrsA and CellAttr.UNDERLINE) != 0)
        assertTrue((attrsA and CellAttr.INVERSE) != 0)

        assertEquals('B'.code, row.getCodePoint(1))
        assertEquals(TerminalColor.DEFAULT, row.getFg(1))
        assertEquals(TerminalColor.DEFAULT, row.getBg(1))
        assertEquals(CellAttr.NONE, row.getAttrs(1))
    }

    @Test
    fun `dsr csi 6 n and da1 csi c emit expected responses`() {
        val responses = mutableListOf<String>()
        val buffer = TerminalBuffer(initialCols = 80, initialRows = 24)
        val emulator = TerminalEmulator(
            buffer = buffer,
            onResponse = { bytes -> responses += String(bytes, StandardCharsets.US_ASCII) },
        )

        emulator.feed("\u001B[5;12H\u001B[6n\u001B[c")

        assertEquals(listOf("\u001B[5;12R", "\u001B[?62;4c"), responses)
    }

    @Test
    fun `osc 0 and osc 2 update window title with bel or st terminator`() {
        val titles = mutableListOf<String>()
        val buffer = TerminalBuffer(initialCols = 80, initialRows = 24)
        val emulator = TerminalEmulator(
            buffer = buffer,
            onTitleChanged = { titles += it },
        )

        emulator.feed("\u001B]0;PowerShell 7\u0007\u001B]2;Git Repo — 中文\u001B\\")

        assertEquals("Git Repo — 中文", buffer.windowTitle)
        assertEquals(listOf("PowerShell 7", "Git Repo — 中文"), titles)
    }

    @Test
    fun `dec private modes toggle cursor visibility and application cursor keys`() {
        val buffer = TerminalBuffer(initialCols = 80, initialRows = 24)
        val emulator = TerminalEmulator(buffer)

        assertTrue(buffer.cursor.visible)
        assertFalse(buffer.applicationCursorKeys)

        emulator.feed("\u001B[?25l\u001B[?1h")
        assertFalse(buffer.cursor.visible)
        assertTrue(buffer.applicationCursorKeys)

        emulator.feed("\u001B[?25h\u001B[?1l")
        assertTrue(buffer.cursor.visible)
        assertFalse(buffer.applicationCursorKeys)
    }

    @Test
    fun `erase display erase line insert and delete operations work correctly`() {
        val buffer = TerminalBuffer(initialCols = 10, initialRows = 4)
        val emulator = TerminalEmulator(buffer)

        emulator.feed("ABCDEFGH")
        emulator.feed("\u001B[1;3H\u001B[2P") // 从第3列删除2个字符 ('C','D')
        assertEquals("ABEFGH", buffer.getScreenRow(0).toPlainText())

        emulator.feed("\u001B[1;3H\u001B[2@XY") // 插入2格并写入 XY
        assertEquals("ABXYEFGH", buffer.getScreenRow(0).toPlainText())

        emulator.feed("\u001B[1;5H\u001B[K") // EL 0: 清除光标到行尾
        assertEquals("ABXY", buffer.getScreenRow(0).toPlainText())
    }
}
