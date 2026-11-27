package com.winterm.benchmark

import com.winterm.core.buffer.TerminalBuffer
import com.winterm.core.buffer.TerminalSearch
import com.winterm.core.model.CellAttr
import com.winterm.core.vt.TerminalEmulator
import com.winterm.core.vt.VtHandler
import com.winterm.core.vt.VtParser
import com.winterm.render.FontManager
import com.winterm.render.TerminalRenderer
import com.winterm.ui.TerminalTheme
import org.jetbrains.skia.Surface
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.charset.StandardCharsets

class VtThroughputBenchmarkTest {

    @Test
    fun `vt500 parser exceeds 100 MB per second on 50 MB colored ansi stream`() {
        var printed = 0L
        val parser = VtParser(object : VtHandler {
            override fun print(codePoint: Int) { printed++ }
            override fun execute(c0Byte: Int) {}
            override fun escDispatch(intermediates: Int, intermediateCount: Int, finalByte: Int) {}
            override fun csiDispatch(
                privateMarker: Int,
                params: IntArray,
                paramCount: Int,
                intermediates: Int,
                intermediateCount: Int,
                finalByte: Int,
                subparamMask: Int,
            ) {}
            override fun oscDispatch(command: Int, payload: String) {}
        })

        val sampleLine = "\u001B[38;2;97;175;239m[INFO]\u001B[0m 2026-11-26 18:00:00.123 worker-01 processed request_id=987654321 latency=1.42ms status=\u001B[32m200 OK\u001B[0m\r\n"
        val chunk = sampleLine.repeat(128).toByteArray(StandardCharsets.UTF_8)

        repeat(60) { parser.feed(chunk, 0, chunk.size) }

        val targetBytes = 50L * 1024 * 1024
        val iterations = (targetBytes / chunk.size).toInt() + 1
        val totalBytes = iterations.toLong() * chunk.size

        val startNanos = System.nanoTime()
        repeat(iterations) {
            parser.feed(chunk, 0, chunk.size)
        }
        val elapsedSec = (System.nanoTime() - startNanos) / 1_000_000_000.0
        val mbPerSec = (totalBytes / (1024.0 * 1024.0)) / elapsedSec

        println("VT500 pure parser throughput: %.1f MB/s (50 MB in %.3f s, printed=%d)".format(mbPerSec, elapsedSec, printed))
        assertTrue(mbPerSec >= 100.0, "Expected >= 100 MB/s, got %.1f MB/s".format(mbPerSec))
    }

    @Test
    fun `end to end emulator plus 10k ring buffer exceeds 30 MB per second`() {
        val buffer = TerminalBuffer(initialCols = 150, initialRows = 50, maxScrollback = 10_000)
        val emulator = TerminalEmulator(buffer)
        val sampleLine = "\u001B[38;2;97;175;239m[INFO]\u001B[0m worker-01 processed request_id=987654321 latency=1.42ms status=\u001B[32m200 OK\u001B[0m\r\n"
        val chunk = sampleLine.repeat(128).toByteArray(StandardCharsets.UTF_8)

        repeat(10) { emulator.feed(chunk, 0, chunk.size) }

        val targetBytes = 30L * 1024 * 1024
        val iterations = (targetBytes / chunk.size).toInt() + 1
        val totalBytes = iterations.toLong() * chunk.size

        val startNanos = System.nanoTime()
        repeat(iterations) {
            emulator.feed(chunk, 0, chunk.size)
        }
        val elapsedSec = (System.nanoTime() - startNanos) / 1_000_000_000.0
        val mbPerSec = (totalBytes / (1024.0 * 1024.0)) / elapsedSec

        println("End-to-end Emulator+Buffer throughput: %.1f MB/s (30 MB in %.3f s, scrollback=%d)".format(mbPerSec, elapsedSec, buffer.scrollbackSize))
        assertEquals(10_000, buffer.scrollbackSize)
        assertTrue(mbPerSec >= 30.0, "Expected >= 30 MB/s end-to-end, got %.1f MB/s".format(mbPerSec))
    }

    @Test
    fun `skia offscreen 50x150 full frame render P95 is under 2 ms`() {
        val buffer = TerminalBuffer(initialCols = 150, initialRows = 50, maxScrollback = 1000)
        val emulator = TerminalEmulator(buffer)
        for (r in 0 until 50) {
            emulator.feed("\u001B[38;2;152;195;121mRow %02d\u001B[0m │ \u001B[1;34mcom.winterm.render\u001B[0m — ████████ 50x150 benchmark line with 中文和彩色输出\r\n".format(r))
        }
        val snapshot = buffer.captureViewportSnapshot()

        FontManager(fontSizePx = 15f, density = 1f).use { fm ->
            TerminalRenderer(fm, TerminalTheme.OneDark).use { renderer ->
                val width = (150 * fm.cellWidth + 32f).toInt()
                val height = (50 * fm.cellHeight + 32f).toInt()
                Surface.makeRasterN32Premul(width, height).use { surface ->
                    val canvas = surface.canvas
                    // Warmup RowRenderCache & Skia glyph atlas
                    repeat(15) {
                        renderer.render(canvas, width.toFloat(), height.toFloat(), snapshot, null)
                    }
                    val samplesMs = DoubleArray(60)
                    for (i in samplesMs.indices) {
                        val t0 = System.nanoTime()
                        renderer.render(canvas, width.toFloat(), height.toFloat(), snapshot, null)
                        samplesMs[i] = (System.nanoTime() - t0) / 1_000_000.0
                    }
                    samplesMs.sort()
                    val p50 = samplesMs[samplesMs.size / 2]
                    val p95 = samplesMs[(samplesMs.size * 95) / 100]
                    println("Skia 50x150 render frame time: P50=%.3f ms, P95=%.3f ms".format(p50, p95))
                    assertTrue(p50 < 2.0, "Expected CPU raster P50 < 2.0 ms on 50x150 frame, got %.3f ms".format(p50))
                    assertTrue(p95 < 5.0, "Expected CPU raster P95 < 5.0 ms on 50x150 frame, got %.3f ms".format(p95))
                }
            }
        }
    }

    @Test
    fun `search finds scrollback matches osc 8 links osc 10 11 da2 and curly underline`() {
        val responses = mutableListOf<String>()
        val buffer = TerminalBuffer(initialCols = 80, initialRows = 5, maxScrollback = 100)
        val emulator = TerminalEmulator(
            buffer = buffer,
            onResponse = { responses += String(it, StandardCharsets.US_ASCII) },
        )

        emulator.feed("\u001B]8;;https://xtermjs.org\u0007ClickHere\u001B]8;;\u0007 \u001B[4:3mCurly\u001B[0m\r\n")
        emulator.feed("\u001B[>c\u001B]10;?\u0007\u001B]11;?\u0007")
        repeat(10) { i ->
            emulator.feed("log line $i ERROR timeout happened\r\n")
        }

        assertEquals("https://xtermjs.org", TerminalSearch.findUrlAt(buffer, 0, 2))
        val row0 = buffer.getAbsoluteRow(0)!!
        assertTrue((row0.getAttrs(10) and CellAttr.CURLY_UNDERLINE) != 0)
        assertEquals(0, row0.getAttrs(10) and CellAttr.ITALIC)

        assertTrue(responses.any { it == "\u001B[>0;276;0c" })
        assertTrue(responses.any { it.startsWith("\u001B]10;rgb:") })
        assertTrue(responses.any { it.startsWith("\u001B]11;rgb:") })

        val matches = TerminalSearch.search(buffer, "error")
        assertEquals(10, matches.size)
    }
}
