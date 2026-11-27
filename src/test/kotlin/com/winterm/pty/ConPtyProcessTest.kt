package com.winterm.pty

import com.winterm.core.buffer.TerminalBuffer
import com.winterm.core.vt.TerminalEmulator
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ConPtyProcessTest {

    @Test
    @EnabledOnOs(OS.WINDOWS)
    fun `conpty spawns cmd echoes marker through vt emulator and closes cleanly`() {
        val buffer = TerminalBuffer(initialCols = 100, initialRows = 25)
        val emulator = TerminalEmulator(buffer)
        val exitLatch = CountDownLatch(1)
        val marker = "WINTERM_CONPTY_OK_2026"

        val pty = ConPtyProcess(
            commandLine = "cmd.exe /c echo $marker",
            initialCols = 100,
            initialRows = 25,
            onOutput = { bytes, len -> emulator.feed(bytes, 0, len) },
            onExit = { exitLatch.countDown() },
        )

        try {
            assertTrue(exitLatch.await(10, TimeUnit.SECONDS), "ConPTY process should exit within 10s")
            val snap = buffer.captureViewportSnapshot()
            val allText = buildString {
                for (line in snap.lines) {
                    for (c in 0 until line.cols) {
                        appendCodePoint(line.codePoints[c])
                    }
                    append('\n')
                }
            }
            assertTrue(allText.contains(marker), "Expected output to contain '$marker', got:\n$allText")
        } finally {
            pty.close()
        }
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    fun `conpty accepts stdin write and echoes command output`() {
        val buffer = TerminalBuffer(initialCols = 100, initialRows = 25)
        val emulator = TerminalEmulator(buffer)
        val marker = "WINTERM_STDIN_ROUNDTRIP_OK"
        val receivedLatch = CountDownLatch(1)

        val pty = ConPtyProcess(
            commandLine = "cmd.exe",
            initialCols = 100,
            initialRows = 25,
            onOutput = { bytes, len ->
                emulator.feed(bytes, 0, len)
                val snap = buffer.captureViewportSnapshot()
                val text = snap.lines.joinToString("\n") { line ->
                    String(line.codePoints, 0, line.cols)
                }
                if (text.contains(marker)) {
                    receivedLatch.countDown()
                }
            },
        )

        try {
            pty.write("echo $marker\r\nexit\r\n".toByteArray())
            assertTrue(receivedLatch.await(10, TimeUnit.SECONDS), "ConPTY should echo stdin command output")
        } finally {
            pty.close()
        }
    }
}
