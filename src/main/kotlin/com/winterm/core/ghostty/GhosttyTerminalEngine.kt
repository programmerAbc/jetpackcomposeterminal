package com.winterm.core.ghostty

import com.winterm.core.buffer.MouseTrackingMode
import com.winterm.core.buffer.RowSnapshot
import com.winterm.core.buffer.SearchMatch
import com.winterm.core.buffer.TerminalRow
import com.winterm.core.buffer.ViewportSnapshot
import com.winterm.core.model.CellAttr
import com.winterm.core.model.CursorShape
import com.winterm.core.model.CursorState
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.IntBuffer
import java.nio.ShortBuffer
import java.nio.charset.StandardCharsets
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 基于官方 libghostty-vt 1.0.2 (Zig 原生 DLL) + 纯 JNI 批量导出的终端核心引擎。
 *
 * 性能特点：
 * - 零 JNA 依赖；
 * - 两阶段最小持锁同步（`nativeBeginUpdate` 微秒级短持锁 → 释放锁后 `nativeEndUpdateAndReadDirty`）；
 * - 无论单帧脏 1 行还是 50×150 满屏 7,500 格全脏，仅需 **1 次 JNI 调用** 批量导出全部脏行。
 */
class GhosttyTerminalEngine(
    initialCols: Int = 120,
    initialRows: Int = 30,
    private val onResponse: (ByteArray) -> Unit = {},
    private val onTitleChanged: (String) -> Unit = {},
) : Closeable {

    private val terminalLock = ReentrantLock()
    private val renderLock = ReentrantLock()

    @Volatile
    private var handle: Long = 0L

    @Volatile
    private var closed = false

    @Volatile
    var dirtyGeneration: Long = 1L
        private set

    @Volatile
    var cols: Int = initialCols.coerceAtLeast(2)
        private set

    @Volatile
    var rows: Int = initialRows.coerceAtLeast(1)
        private set

    @Volatile
    var windowTitle: String = "WinTerm Compose"
        private set

    // 复用的 DirectByteBuffer（零 malloc/free、零 Get*ArrayElements 拷贝）
    private val meta4 = LongArray(4)
    private val cursorMeta6 = IntArray(6)
    private val sbOut3 = LongArray(3)
    private var bufCols: Int = cols
    private var bufRows: Int = rows
    private var dirtyFlagsBuf: ByteBuffer = ByteBuffer.allocateDirect(rows)
    private var wrappedFlagsBuf: ByteBuffer = ByteBuffer.allocateDirect(rows)
    private var flatCodePointsBuf: ByteBuffer = ByteBuffer.allocateDirect(cols * rows * 4).order(ByteOrder.nativeOrder())
    private var flatFgBuf: ByteBuffer = ByteBuffer.allocateDirect(cols * rows * 4).order(ByteOrder.nativeOrder())
    private var flatBgBuf: ByteBuffer = ByteBuffer.allocateDirect(cols * rows * 4).order(ByteOrder.nativeOrder())
    private var flatAttrsBuf: ByteBuffer = ByteBuffer.allocateDirect(cols * rows * 2).order(ByteOrder.nativeOrder())
    private var flatCodePointsView: IntBuffer = flatCodePointsBuf.asIntBuffer()
    private var flatFgView: IntBuffer = flatFgBuf.asIntBuffer()
    private var flatBgView: IntBuffer = flatBgBuf.asIntBuffer()
    private var flatAttrsView: ShortBuffer = flatAttrsBuf.asShortBuffer()
    private var flatGraphemes = arrayOfNulls<String>(cols * rows)

    private var cachedRows: Array<RowSnapshot> = Array(rows) { TerminalRow(cols).snapshot() }
    private var lastSnapshot: ViewportSnapshot = emptySnapshot()
    private var syncHoldStartNanos: Long = 0L

    init {
        val h = GhosttyNative.nativeCreate(this, cols, rows)
        check(h != 0L) { "GhosttyNative.nativeCreate failed" }
        handle = h
    }

    /** 由 native C 回调（GHOSTTY_TERMINAL_OPT_WRITE_PTY），ProGuard 需保留签名 */
    @Suppress("unused")
    fun onNativeResponse(bytes: ByteArray) {
        onResponse(bytes)
    }

    /** 由 native C 回调（GHOSTTY_TERMINAL_OPT_TITLE_CHANGED），ProGuard 需保留签名 */
    @Suppress("unused")
    fun onNativeTitleChanged(utf8Bytes: ByteArray) {
        val title = String(utf8Bytes, StandardCharsets.UTF_8)
        windowTitle = title
        onTitleChanged(title)
    }

    fun updateDefaultColors(fgArgb: Int, bgArgb: Int) {
        terminalLock.withLock {
            val h = handle
            if (h != 0L) {
                GhosttyNative.nativeSetDefaultColors(h, fgArgb, bgArgb)
            }
        }
    }

    /** 零拷贝喂入 DirectByteBuffer（ConPTY 读线程直通路径，零 malloc / 零数组拷贝） */
    fun feedDirect(directBuf: ByteBuffer, offset: Int = 0, length: Int) {
        if (closed || length <= 0) return
        terminalLock.withLock {
            val h = handle
            if (h == 0L) return
            GhosttyNative.nativeVtWriteDirect(h, directBuf, offset, length)
            dirtyGeneration++
        }
    }

    fun feed(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset) {
        if (closed || length <= 0) return
        terminalLock.withLock {
            val h = handle
            if (h == 0L) return
            GhosttyNative.nativeVtWrite(h, bytes, offset, length)
            dirtyGeneration++
        }
    }

    fun feed(text: String) {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        feed(bytes, 0, bytes.size)
    }

    fun resize(newCols: Int, newRows: Int, cellWidthPx: Int = 9, cellHeightPx: Int = 18): Boolean {
        val targetCols = newCols.coerceAtLeast(2)
        val targetRows = newRows.coerceAtLeast(1)
        return terminalLock.withLock {
            val h = handle
            if (h == 0L || (targetCols == cols && targetRows == rows)) return false
            if (GhosttyNative.nativeResize(h, targetCols, targetRows, cellWidthPx.coerceAtLeast(1), cellHeightPx.coerceAtLeast(1))) {
                cols = targetCols
                rows = targetRows
                dirtyGeneration++
                true
            } else {
                false
            }
        }
    }

    private fun queryDecMode(modeNum: Int): Boolean = terminalLock.withLock {
        val h = handle
        h != 0L && GhosttyNative.nativeQueryDecMode(h, modeNum)
    }

    val applicationCursorKeys: Boolean get() = queryDecMode(1)
    val bracketedPasteMode: Boolean get() = queryDecMode(2004)
    val sgrMouseMode: Boolean get() = queryDecMode(1006)

    val mouseTrackingMode: MouseTrackingMode
        get() = when {
            queryDecMode(1003) -> MouseTrackingMode.ANY_EVENT
            queryDecMode(1002) -> MouseTrackingMode.BUTTON_EVENT
            queryDecMode(1000) -> MouseTrackingMode.NORMAL
            else -> MouseTrackingMode.NONE
        }

    fun scrollViewportBy(deltaLines: Int) {
        terminalLock.withLock {
            val h = handle
            if (h != 0L) {
                GhosttyNative.nativeScrollDelta(h, deltaLines)
                dirtyGeneration++
            }
        }
    }

    fun setScrollOffset(offsetFromBottom: Int) {
        terminalLock.withLock {
            val h = handle
            if (h == 0L) return
            GhosttyNative.nativeGetScrollbar(h, sbOut3)
            val maxTop = (sbOut3[0] - sbOut3[2]).coerceAtLeast(0L)
            val targetTop = (maxTop - offsetFromBottom.toLong()).coerceIn(0L, maxTop)
            GhosttyNative.nativeScrollToRow(h, targetTop)
            dirtyGeneration++
        }
    }

    fun resetViewportScroll() {
        terminalLock.withLock {
            val h = handle
            if (h != 0L) {
                GhosttyNative.nativeScrollToBottom(h)
                dirtyGeneration++
            }
        }
    }

    fun scrollToAbsoluteRow(targetAbsRow: Int) {
        terminalLock.withLock {
            val h = handle
            if (h != 0L) {
                GhosttyNative.nativeScrollToRow(h, (targetAbsRow - rows / 2).coerceAtLeast(0).toLong())
                dirtyGeneration++
            }
        }
    }

    private fun ensureFlatBuffers(c: Int, r: Int) {
        if (c == bufCols && r == bufRows) return
        bufCols = c
        bufRows = r
        val total = c * r
        dirtyFlagsBuf = ByteBuffer.allocateDirect(r)
        wrappedFlagsBuf = ByteBuffer.allocateDirect(r)
        flatCodePointsBuf = ByteBuffer.allocateDirect(total * 4).order(ByteOrder.nativeOrder())
        flatFgBuf = ByteBuffer.allocateDirect(total * 4).order(ByteOrder.nativeOrder())
        flatBgBuf = ByteBuffer.allocateDirect(total * 4).order(ByteOrder.nativeOrder())
        flatAttrsBuf = ByteBuffer.allocateDirect(total * 2).order(ByteOrder.nativeOrder())
        flatCodePointsView = flatCodePointsBuf.asIntBuffer()
        flatFgView = flatFgBuf.asIntBuffer()
        flatBgView = flatBgBuf.asIntBuffer()
        flatAttrsView = flatAttrsBuf.asShortBuffer()
        flatGraphemes = arrayOfNulls(total)
        cachedRows = Array(r) { TerminalRow(c).snapshot() }
    }

    /** 两阶段同步 + 单次零 malloc DirectByteBuffer JNI 批量导出全部脏行（遵循 DEC 2026 同步刷新防闪烁） */
    fun captureViewportSnapshot(): ViewportSnapshot = renderLock.withLock {
        if (closed) return lastSnapshot
        val h: Long
        val gen: Long

        terminalLock.withLock {
            h = handle
            if (h == 0L) return lastSnapshot
            // 遵循 DEC 2026 (Synchronized Output)：TUI 正在批量清屏+重绘中间态时暂缓提交画面（80ms 超时兜底）
            if (GhosttyNative.nativeQueryDecMode(h, 2026)) {
                val now = System.nanoTime()
                if (syncHoldStartNanos == 0L) {
                    syncHoldStartNanos = now
                    return lastSnapshot
                } else if (now - syncHoldStartNanos < 80_000_000L) {
                    return lastSnapshot
                }
            } else {
                syncHoldStartNanos = 0L
            }
            GhosttyNative.nativeBeginUpdate(h, meta4)
            gen = dirtyGeneration
        }

        val isAlt = meta4[0] != 0L
        val sbTotal = meta4[1].toInt()
        val sbOffset = meta4[2].toInt()
        val sbLen = meta4[3].toInt()

        var dirtyState = GhosttyNative.nativeEndUpdateAndReadDirtyDirect(
            h, cursorMeta6, bufCols, bufRows,
            dirtyFlagsBuf, wrappedFlagsBuf,
            flatCodePointsBuf, flatFgBuf, flatBgBuf, flatAttrsBuf, flatGraphemes,
        )
        val rsCols = cursorMeta6[0].coerceAtLeast(1)
        val rsRows = cursorMeta6[1].coerceAtLeast(1)

        if (dirtyState == -1) {
            ensureFlatBuffers(rsCols, rsRows)
            dirtyState = GhosttyNative.nativeEndUpdateAndReadDirtyDirect(
                h, cursorMeta6, bufCols, bufRows,
                dirtyFlagsBuf, wrappedFlagsBuf,
                flatCodePointsBuf, flatFgBuf, flatBgBuf, flatAttrsBuf, flatGraphemes,
            )
        }

        if (dirtyState > 0) {
            for (r in 0 until rsRows) {
                if (dirtyFlagsBuf.get(r).toInt() == 0) continue
                val base = r * rsCols
                val cpRow = IntArray(rsCols)
                val fgRow = IntArray(rsCols)
                val bgRow = IntArray(rsCols)
                val attrRow = ShortArray(rsCols)
                flatCodePointsView.position(base).get(cpRow, 0, rsCols)
                flatFgView.position(base).get(fgRow, 0, rsCols)
                flatBgView.position(base).get(bgRow, 0, rsCols)
                flatAttrsView.position(base).get(attrRow, 0, rsCols)
                var gMap: MutableMap<Int, String>? = null
                for (c in 0 until rsCols) {
                    if ((attrRow[c].toInt() and CellAttr.HAS_GRAPHEME) != 0) {
                        val g = flatGraphemes[base + c]
                        if (g != null) {
                            val map = gMap ?: HashMap<Int, String>(4).also { gMap = it }
                            map[c] = g
                            flatGraphemes[base + c] = null
                        }
                    }
                }
                cachedRows[r] = RowSnapshot(
                    cols = rsCols,
                    version = TerminalRow.nextGlobalVersion(),
                    codePoints = cpRow,
                    fg = fgRow,
                    bg = bgRow,
                    attrs = attrRow,
                    graphemes = gMap,
                    isWrapped = wrappedFlagsBuf.get(r).toInt() != 0,
                )
            }
        }

        val cursorState = CursorState(
            col = cursorMeta6[2],
            row = cursorMeta6[3],
            visible = cursorMeta6[4] != 0,
            shape = when (cursorMeta6[5]) {
                0 -> CursorShape.BAR
                2 -> CursorShape.UNDERLINE
                else -> CursorShape.BLOCK
            },
        )

        val sbSize = if (isAlt) 0 else (sbTotal - sbLen).coerceAtLeast(0)
        val scrollOffsetFromBottom = if (isAlt) 0 else (sbSize - sbOffset).coerceIn(0, sbSize)

        lastSnapshot = ViewportSnapshot(
            cols = rsCols,
            rows = rsRows,
            topAbsRow = if (isAlt) 0 else sbOffset,
            totalLines = if (isAlt) rsRows else sbTotal.coerceAtLeast(rsRows),
            scrollOffset = scrollOffsetFromBottom,
            scrollbackSize = sbSize,
            isAlternateScreen = isAlt,
            cursor = cursorState,
            windowTitle = windowTitle,
            generation = gen,
            lines = cachedRows.copyOf(),
        )
        return lastSnapshot
    }

    fun extractText(startAbsRow: Int, startCol: Int, endAbsRow: Int, endCol: Int): String {
        val snap = lastSnapshot
        var r1 = startAbsRow
        var c1 = startCol
        var r2 = endAbsRow
        var c2 = endCol
        if (r1 > r2 || (r1 == r2 && c1 > c2)) {
            val tr = r1; r1 = r2; r2 = tr
            val tc = c1; c1 = c2; c2 = tc
        }
        val sb = StringBuilder()
        for (absRow in r1..r2) {
            val viewIdx = absRow - snap.topAbsRow
            if (viewIdx !in snap.lines.indices) continue
            val row = snap.lines[viewIdx]
            val fromC = if (absRow == r1) c1.coerceIn(0, row.cols - 1) else 0
            val toC = if (absRow == r2) c2.coerceIn(0, row.cols - 1) else row.cols - 1
            val lineSb = StringBuilder()
            for (c in fromC..toC) {
                if ((row.getAttrs(c) and CellAttr.WIDE_CONTINUATION) != 0) continue
                val g = row.getGrapheme(c)
                if (g != null) lineSb.append(g) else lineSb.appendCodePoint(row.codePoints[c])
            }
            val nextIdx = viewIdx + 1
            val joinsNext = absRow < r2 && nextIdx in snap.lines.indices && snap.lines[nextIdx].isWrapped
            var end = lineSb.length
            if (!joinsNext) {
                while (end > 0 && lineSb[end - 1] == ' ') end--
            }
            sb.append(lineSb, 0, end)
            if (absRow < r2 && !joinsNext) sb.append('\n')
        }
        return sb.toString()
    }

    fun findWordBounds(absRow: Int, col: Int): Pair<Int, Int>? {
        val snap = lastSnapshot
        val viewIdx = absRow - snap.topAbsRow
        if (viewIdx !in snap.lines.indices) return null
        val row = snap.lines[viewIdx]
        if (col !in 0 until row.cols) return null
        var target = col
        if ((row.getAttrs(target) and CellAttr.WIDE_CONTINUATION) != 0 && target > 0) target--
        if (isWordSeparator(row.codePoints[target])) return target to target

        var start = target
        while (start > 0) {
            val prev = if ((row.getAttrs(start - 1) and CellAttr.WIDE_CONTINUATION) != 0 && start - 2 >= 0) start - 2 else start - 1
            if (isWordSeparator(row.codePoints[prev])) break
            start = prev
        }
        var end = target
        if ((row.getAttrs(end) and CellAttr.WIDE_LEAD) != 0 && end + 1 < row.cols) end++
        while (end + 1 < row.cols) {
            val next = end + 1
            if (isWordSeparator(row.codePoints[next])) break
            end = if ((row.getAttrs(next) and CellAttr.WIDE_LEAD) != 0 && next + 1 < row.cols) next + 1 else next
        }
        return start to end
    }

    fun searchViewport(query: String): List<SearchMatch> {
        if (query.isEmpty()) return emptyList()
        val snap = lastSnapshot
        val needle = query.lowercase()
        val results = ArrayList<SearchMatch>()
        for (i in snap.lines.indices) {
            val row = snap.lines[i]
            val sb = StringBuilder(row.cols)
            val charToCol = IntArray(row.cols * 2)
            var len = 0
            for (c in 0 until row.cols) {
                if ((row.getAttrs(c) and CellAttr.WIDE_CONTINUATION) != 0) continue
                val cp = row.codePoints[c]
                val cc = Character.charCount(cp)
                if (len + cc <= charToCol.size) {
                    for (k in 0 until cc) charToCol[len + k] = c
                }
                sb.appendCodePoint(cp)
                len += cc
            }
            val lower = sb.toString().lowercase()
            var idx = lower.indexOf(needle, 0)
            while (idx >= 0) {
                val sCol = charToCol[idx]
                val lastIdx = (idx + needle.length - 1).coerceAtMost(len - 1)
                var eCol = charToCol[lastIdx] + 1
                if (eCol < row.cols && (row.getAttrs(eCol) and CellAttr.WIDE_CONTINUATION) != 0) eCol++
                results += SearchMatch(snap.topAbsRow + i, sCol, eCol)
                idx = lower.indexOf(needle, idx + needle.length.coerceAtLeast(1))
            }
        }
        return results
    }

    fun findUrlAt(absRow: Int, col: Int): String? {
        val snap = lastSnapshot
        val viewIdx = absRow - snap.topAbsRow
        if (viewIdx !in snap.lines.indices) return null

        // 拼接跨行软折行（isWrapped）的完整逻辑行，防止长链接折行被截断
        var startIdx = viewIdx
        while (startIdx > 0 && snap.lines[startIdx].isWrapped) {
            startIdx--
        }
        var endIdx = viewIdx
        while (endIdx + 1 < snap.lines.size && snap.lines[endIdx + 1].isWrapped) {
            endIdx++
        }

        val sb = StringBuilder()
        val charToRow = ArrayList<Int>(128)
        val charToCol = ArrayList<Int>(128)
        for (ri in startIdx..endIdx) {
            val row = snap.lines[ri]
            for (c in 0 until row.cols) {
                if ((row.getAttrs(c) and CellAttr.WIDE_CONTINUATION) != 0) continue
                val cp = row.codePoints[c]
                val cc = Character.charCount(cp)
                repeat(cc) {
                    charToRow.add(ri)
                    charToCol.add(c)
                }
                sb.appendCodePoint(cp)
            }
        }
        val text = sb.toString()
        for (m in URL_REGEX.findAll(text)) {
            val hit = (m.range.first..m.range.last).any { idx ->
                idx < charToRow.size && charToRow[idx] == viewIdx && charToCol[idx] == col
            }
            if (hit) {
                return m.value.trimEnd('.', ',', ';', ':', ')', ']', '}', '>', '\'', '"')
            }
        }
        return null
    }

    private fun isWordSeparator(cp: Int): Boolean = cp == 0x20 || cp == 0 || cp in WORD_SEPARATORS

    private fun emptySnapshot(): ViewportSnapshot = ViewportSnapshot(
        cols = cols,
        rows = rows,
        topAbsRow = 0,
        totalLines = rows,
        scrollOffset = 0,
        scrollbackSize = 0,
        isAlternateScreen = false,
        cursor = CursorState(),
        windowTitle = windowTitle,
        generation = 0L,
        lines = cachedRows,
    )

    override fun close() {
        if (closed) return
        closed = true
        renderLock.withLock {
            terminalLock.withLock {
                val h = handle
                handle = 0L
                if (h != 0L) {
                    GhosttyNative.nativeDestroy(h)
                }
            }
        }
    }

    companion object {
        private val URL_REGEX = Regex("""(?:https?://|www\.)[^\s<>"'`\])}>]+""", RegexOption.IGNORE_CASE)
        private val WORD_SEPARATORS = setOf(
            '('.code, ')'.code, '['.code, ']'.code, '{'.code, '}'.code,
            '<'.code, '>'.code, '\''.code, '"'.code, '`'.code,
            ','.code, ';'.code, '|'.code, '&'.code, '='.code,
        )
    }
}
