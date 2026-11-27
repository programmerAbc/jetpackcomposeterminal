package com.winterm.core.ghostty

import com.winterm.core.model.CellAttr
import com.winterm.core.model.TerminalColor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import java.nio.charset.StandardCharsets

class GhosttyTerminalEngineTest {

    @Test
    @EnabledOnOs(OS.WINDOWS)
    fun `libghostty-vt parses utf8 truecolor curly underline dsr and osc title`() {
        val replies = mutableListOf<String>()
        val titles = mutableListOf<String>()

        GhosttyTerminalEngine(
            initialCols = 80,
            initialRows = 24,
            onResponse = { replies += String(it, StandardCharsets.US_ASCII) },
            onTitleChanged = { titles += it },
        ).use { engine ->
            engine.feed("\u001B]2;Ghostty Powered\u0007")
            engine.feed("\u001B[1;4:3;38;2;255;128;64mHello 中文\u001B[0m\u001B[6n")

            val snap = engine.captureViewportSnapshot()
            val row0 = snap.lines[0]
            assertEquals('H'.code, row0.codePoints[0])
            assertEquals(TerminalColor.rgb(255, 128, 64), row0.getFg(0))
            assertTrue((row0.getAttrs(0) and CellAttr.BOLD) != 0)
            assertTrue((row0.getAttrs(0) and CellAttr.CURLY_UNDERLINE) != 0)
            assertEquals('中'.code, row0.codePoints[6])
            assertTrue((row0.getAttrs(6) and CellAttr.WIDE_LEAD) != 0)
            assertTrue((row0.getAttrs(7) and CellAttr.WIDE_CONTINUATION) != 0)

            assertEquals("Ghostty Powered", engine.windowTitle)
            assertTrue(titles.contains("Ghostty Powered"))
            assertTrue(replies.any { it.startsWith("\u001B[1;") && it.endsWith("R") }, "Expected DSR reply, got $replies")
        }
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    fun `libghostty-vt handles alternate screen scrollback and modes`() {
        GhosttyTerminalEngine(initialCols = 40, initialRows = 5).use { engine ->
            engine.feed("MainLine\r\n")
            engine.feed("\u001B[?1049h\u001B[HAltLine\u001B[?2004h\u001B[?1h")
            val altSnap = engine.captureViewportSnapshot()
            assertTrue(altSnap.isAlternateScreen)
            assertTrue(engine.bracketedPasteMode)
            assertTrue(engine.applicationCursorKeys)
            assertEquals('A'.code, altSnap.lines[0].codePoints[0])

            engine.feed("\u001B[?1049l")
            val mainSnap = engine.captureViewportSnapshot()
            assertFalse(mainSnap.isAlternateScreen)
            assertEquals('M'.code, mainSnap.lines[0].codePoints[0])
        }
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    fun `libghostty-vt end to end throughput on 30 MB colored stream`() {
        GhosttyTerminalEngine(initialCols = 150, initialRows = 50).use { engine ->
            val sampleLine = "\u001B[38;2;97;175;239m[INFO]\u001B[0m worker-01 processed request_id=987654321 latency=1.42ms status=\u001B[32m200 OK\u001B[0m\r\n"
            val chunk = sampleLine.repeat(128).toByteArray(StandardCharsets.UTF_8)
            val directChunk = java.nio.ByteBuffer.allocateDirect(chunk.size).apply { put(chunk); flip() }

            repeat(5) { engine.feedDirect(directChunk, 0, chunk.size) }

            val targetBytes = 30L * 1024 * 1024
            val iterations = (targetBytes / chunk.size).toInt() + 1
            val totalBytes = iterations.toLong() * chunk.size

            val t0 = System.nanoTime()
            repeat(iterations) {
                engine.feedDirect(directChunk, 0, chunk.size)
            }
            val elapsedSec = (System.nanoTime() - t0) / 1_000_000_000.0
            val mbPerSec = (totalBytes / (1024.0 * 1024.0)) / elapsedSec
            println("libghostty-vt 1.0.2 zero-copy DirectBuffer JNI E2E throughput: %.1f MB/s (30 MB in %.3f s)".format(mbPerSec, elapsedSec))
            assertTrue(mbPerSec >= 30.0, "Expected >= 30 MB/s, got %.1f MB/s".format(mbPerSec))
        }
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    fun `pure jni single-call 50x150 full dirty frame read is ultra fast`() {
        GhosttyTerminalEngine(initialCols = 150, initialRows = 50).use { engine ->
            val fullScreenText = buildString {
                for (r in 0 until 50) {
                    append("\u001B[38;2;152;195;121mRow %02d\u001B[0m | 50x150 JNI batch benchmark 中文与彩色样式行\r\n".format(r))
                }
            }.toByteArray(StandardCharsets.UTF_8)

            // Warmup
            repeat(10) {
                engine.feed(fullScreenText)
                engine.captureViewportSnapshot()
            }

            val samplesMs = DoubleArray(40)
            for (i in samplesMs.indices) {
                // 每次重写整屏迫使全部 50 行变脏，测单次 JNI 导出 7,500 格的耗时
                engine.feed("\u001B[H")
                engine.feed(fullScreenText)
                val t0 = System.nanoTime()
                engine.captureViewportSnapshot()
                samplesMs[i] = (System.nanoTime() - t0) / 1_000_000.0
            }
            samplesMs.sort()
            val p50 = samplesMs[samplesMs.size / 2]
            val p95 = samplesMs[(samplesMs.size * 95) / 100]
            println("Pure JNI 50x150 FULL-DIRTY (7,500 cells) snapshot read: P50=%.3f ms, P95=%.3f ms".format(p50, p95))
            assertTrue(p50 < 1.0, "Expected JNI 50x150 full-dirty read P50 < 1.0 ms, got %.3f ms".format(p50))
        }
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    fun `tui clear screen and erase below cursor leaves zero ghost lines`() {
        GhosttyTerminalEngine(initialCols = 80, initialRows = 24).use { engine ->
            // 1. 模拟 agy CLI 绘制 10 行菜单
            val menu = buildString {
                append("header\r\n")
                append("box_top\r\n")
                append("box_bot\r\n")
                for (i in 1..7) append("menu_item_$i\r\n")
                append("esc to cancel\r\n")
                append("footer status")
            }
            engine.feed(menu)
            val snap1 = engine.captureViewportSnapshot()
            assertTrue(rowText(snap1.lines[10]).startsWith("esc to cancel"))

            // 2. 模拟 Ink/React TUI 上移 8 行 + CSI 0J 清屏到末尾 + 重绘 2 行
            engine.feed("\u001B[8A\r\u001B[0J? for shortcuts\r\nfooter new")
            val snap2 = engine.captureViewportSnapshot()
            for (r in 5 until 15) {
                val txt = rowText(snap2.lines[r]).trim()
                assertEquals("", txt, "Row $r should be cleared after CSI 0J, got '$txt'")
            }

            // 3. 模拟 CSI 2J 清整屏
            engine.feed("\u001B[2J\u001B[HPS> ")
            val snap3 = engine.captureViewportSnapshot()
            assertEquals("PS>", rowText(snap3.lines[0]).trim())
            for (r in 1 until 15) {
                val txt = rowText(snap3.lines[r]).trim()
                assertEquals("", txt, "Row $r should be cleared after CSI 2J, got '$txt'")
            }

            // 4. 模拟 Ink/React 逐行 CSI 2K + CSI 1A 向上擦除
            engine.feed("\u001B[H")
            for (i in 0..9) engine.feed("line_${i}_content_here\r\n")
            engine.captureViewportSnapshot()
            // 从第 10 行逐行向上擦除 10 行（Ink eraseLines 经典序列）
            val eraseLines = "\u001B[2K\u001B[1A".repeat(10) + "\u001B[2K\u001B[G"
            engine.feed(eraseLines)
            val snap4 = engine.captureViewportSnapshot()
            for (r in 0..10) {
                val txt = rowText(snap4.lines[r]).trim()
                assertEquals("", txt, "Row $r should be cleared after Ink eraseLines, got '$txt'")
            }
        }
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    fun `conpty openconsole handles ink eraseLines without leaving ghost lines`() {
        val engine = GhosttyTerminalEngine(initialCols = 100, initialRows = 30)
        val latch = java.util.concurrent.CountDownLatch(1)
        // 用 powershell 输出 10 行菜单，再用 Ink 经典 eraseLines 擦掉并输出 DONE
        val esc = "\u001B"
        val eraseSeq = ("${esc}[2K${esc}[1A").repeat(8) + "${esc}[2K${esc}[G"
        val script = """
            Write-Host "HEADER"
            for (${'$'}i=1; ${'$'}i -le 8; ${'$'}i++) { Write-Host "  menu_item_${'$'}i" }
            Write-Host -NoNewline "  esc to cancel"
            Start-Sleep -Milliseconds 120
            [Console]::Write("$eraseSeq")
            Write-Host "CLEAN_DONE"
        """.trimIndent()
        val encoded = java.util.Base64.getEncoder().encodeToString(script.toByteArray(StandardCharsets.UTF_16LE))
        val pty = com.winterm.pty.ConPtyProcess(
            commandLine = "powershell.exe -NoLogo -NoProfile -EncodedCommand $encoded",
            initialCols = 100,
            initialRows = 30,
            onDirectOutput = { buf, len -> engine.feedDirect(buf, 0, len) },
            onExit = { latch.countDown() },
        )
        try {
            assertTrue(latch.await(10, java.util.concurrent.TimeUnit.SECONDS), "PowerShell script timed out")
            Thread.sleep(100)
            val snap = engine.captureViewportSnapshot()
            val allRows = (0 until snap.rows).map { r -> r to rowText(snap.lines[r]).trim() }.filter { it.second.isNotEmpty() }
            println("OpenConsole Ink eraseLines result rows: $allRows")
            assertFalse(
                allRows.any { it.second.contains("esc to cancel") || it.second.contains("menu_item_") },
                "Ghost lines left after Ink eraseLines through OpenConsole: $allRows"
            )
            assertTrue(allRows.any { it.second.contains("CLEAN_DONE") }, "Expected CLEAN_DONE in $allRows")
        } finally {
            pty.close()
            engine.close()
        }
    }

    private fun rowText(row: com.winterm.core.buffer.RowSnapshot): String =
        buildString(row.cols) {
            for (c in 0 until row.cols) {
                val cp = row.codePoints[c]
                if (cp > 0) appendCodePoint(cp) else append(' ')
            }
        }
}
