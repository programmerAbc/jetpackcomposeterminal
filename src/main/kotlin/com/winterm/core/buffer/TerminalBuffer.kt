package com.winterm.core.buffer

import com.winterm.core.model.CellAttr
import com.winterm.core.model.CursorState
import com.winterm.core.model.PenStyle
import com.winterm.core.model.TerminalColor
import com.winterm.core.unicode.UnicodeWidth
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

enum class MouseTrackingMode {
    NONE,
    NORMAL,       // DEC 1000: 按下/释放/滚轮
    BUTTON_EVENT, // DEC 1002: 按住拖拽移动
    ANY_EVENT,    // DEC 1003: 任意鼠标移动
}

/**
 * 终端屏幕与环形 Scrollback 核心缓冲（纯 Kotlin，无 UI 依赖）。
 *
 * Phase 2 增强：
 * - 主屏 / 备用屏（DEC 1049 / 1047 / 47）独立缓冲与状态保存；
 * - 同步输出（DEC 2026）防 TUI 撕裂/闪烁；
 * - 括号粘贴（DEC 2004）、鼠标上报模式（DEC 1000/1002/1003/1006）；
 * - 窗口水平缩放 Reflow（参考 xterm.js BufferReflow 逻辑行合并重排与光标追踪）。
 */
class TerminalBuffer(
    initialCols: Int = 120,
    initialRows: Int = 30,
    val maxScrollback: Int = 10_000,
) {
    val lock = ReentrantLock()

    var cols: Int = initialCols.coerceAtLeast(2)
        private set
    var rows: Int = initialRows.coerceAtLeast(1)
        private set

    private var primaryScreen: Array<TerminalRow> = Array(rows) { TerminalRow(cols) }
    private var alternateScreen: Array<TerminalRow> = Array(rows) { TerminalRow(cols) }

    var isAlternateScreen: Boolean = false
        private set

    private val activeScreen: Array<TerminalRow>
        get() = if (isAlternateScreen) alternateScreen else primaryScreen

    // 固定容量环形 Scrollback 缓冲（仅主屏使用，复用 TerminalRow 对象）
    private val scrollbackRing: Array<TerminalRow?> = arrayOfNulls(maxScrollback.coerceAtLeast(1))
    private var scrollbackHead: Int = 0
    var scrollbackSize: Int = 0
        private set

    val cursor: CursorState = CursorState()
    var pen: PenStyle = PenStyle.DEFAULT

    // 滚动区域（DECSTBM，0-based 包含上下边界）
    var scrollTop: Int = 0
        private set
    var scrollBottom: Int = rows - 1
        private set

    // 终端模式位
    var autoWrapMode: Boolean = true            // DECAWM (?7)
    var applicationCursorKeys: Boolean = false  // DECCKM (?1)
    var originMode: Boolean = false             // DECOM (?6)
    var bracketedPasteMode: Boolean = false     // DEC 2004
    var mouseTrackingMode: MouseTrackingMode = MouseTrackingMode.NONE
    var sgrMouseMode: Boolean = false           // DEC 1006
    var synchronizedOutput: Boolean = false     // DEC 2026
        private set
    private var syncStartNanos: Long = 0L
    private var pendingSyncDirty: Boolean = false

    // 当前 OSC 8 超链接 URI（空串表示无超链接）
    var activeHyperlink: String? = null

    // 窗口标题（OSC 0 / OSC 2）
    var windowTitle: String = "WinTerm Compose"

    // 保存的光标状态（DECSC / DECRC 与 DEC 1049 备用屏切换）
    private var savedCursor: CursorState? = null
    private var savedPen: PenStyle? = null
    private var altSavedCursor: CursorState? = null
    private var altSavedPen: PenStyle? = null

    /** 全局脏版本号（供 VSync 判断是否需要重绘） */
    @Volatile
    var dirtyGeneration: Long = 1L
        private set

    /** 视口向上回看的历史行数（0 表示紧贴最新底部输出；备用屏恒为 0） */
    var scrollOffset: Int = 0
        private set

    private fun markDirty() {
        if (synchronizedOutput) {
            // 安全保护：若 TUI 超过 120ms 未关闭 DEC 2026，自动放行防止画面卡死
            if (System.nanoTime() - syncStartNanos < 120_000_000L) {
                pendingSyncDirty = true
                return
            }
            synchronizedOutput = false
        }
        dirtyGeneration++
    }

    fun setSynchronizedOutput(enabled: Boolean) {
        if (enabled) {
            synchronizedOutput = true
            syncStartNanos = System.nanoTime()
            pendingSyncDirty = false
        } else {
            synchronizedOutput = false
            if (pendingSyncDirty) {
                pendingSyncDirty = false
                dirtyGeneration++
            }
        }
    }

    /** 切换到备用屏（DEC 1049 / 1047 / 47） */
    fun enterAlternateScreen(saveCursorAndClear: Boolean) {
        if (isAlternateScreen) return
        if (saveCursorAndClear) {
            altSavedCursor = cursor.copyState()
            altSavedPen = pen
        }
        isAlternateScreen = true
        scrollOffset = 0
        scrollTop = 0
        scrollBottom = rows - 1
        for (r in 0 until rows) {
            alternateScreen[r].clear()
        }
        if (saveCursorAndClear) {
            cursor.col = 0
            cursor.row = 0
            cursor.pendingWrap = false
        }
        markDirty()
    }

    /** 退出备用屏切回主屏 */
    fun exitAlternateScreen(restoreCursor: Boolean) {
        if (!isAlternateScreen) return
        isAlternateScreen = false
        scrollTop = 0
        scrollBottom = rows - 1
        if (restoreCursor) {
            altSavedCursor?.let {
                cursor.col = it.col.coerceIn(0, cols - 1)
                cursor.row = it.row.coerceIn(0, rows - 1)
                cursor.visible = it.visible
                cursor.shape = it.shape
                cursor.pendingWrap = false
            }
            altSavedPen?.let { pen = it }
        }
        markDirty()
    }

    /** 写入单个可打印字符（支持宽字符、零宽组合字符、Pending Wrap、覆盖半格清理） */
    fun putCodePoint(codePoint: Int) {
        val width = UnicodeWidth.charWidth(codePoint)
        if (width == 0) {
            appendCombiningToPreviousCell(codePoint)
            return
        }

        if (cursor.pendingWrap) {
            if (autoWrapMode) {
                cursor.col = 0
                lineFeedInternal(wrapped = true)
            }
            cursor.pendingWrap = false
        }

        val screen = activeScreen
        if (width == 2 && cursor.col == cols - 1) {
            if (autoWrapMode) {
                clearBrokenWideCell(screen[cursor.row], cursor.col)
                screen[cursor.row].clearRange(cursor.col, cols, pen.bg)
                cursor.col = 0
                lineFeedInternal(wrapped = true)
            } else {
                return
            }
        }

        val rowObj = activeScreen[cursor.row]
        val link = activeHyperlink
        if (width == 1) {
            clearBrokenWideCell(rowObj, cursor.col)
            rowObj.setCell(cursor.col, codePoint, pen, hyperlink = link)
            if (cursor.col == cols - 1) {
                if (autoWrapMode) cursor.pendingWrap = true
            } else {
                cursor.col++
            }
        } else {
            clearBrokenWideCell(rowObj, cursor.col)
            clearBrokenWideCell(rowObj, cursor.col + 1)
            rowObj.setCell(cursor.col, codePoint, pen, CellAttr.WIDE_LEAD, hyperlink = link)
            rowObj.setCell(cursor.col + 1, TerminalRow.SPACE, pen, CellAttr.WIDE_CONTINUATION, hyperlink = link)
            if (cursor.col + 2 >= cols) {
                cursor.col = cols - 1
                if (autoWrapMode) cursor.pendingWrap = true
            } else {
                cursor.col += 2
            }
        }
        markDirty()
    }

    private fun appendCombiningToPreviousCell(combiningCp: Int) {
        val targetCol = when {
            cursor.pendingWrap -> cursor.col
            cursor.col > 0 -> cursor.col - 1
            else -> return
        }
        val rowObj = activeScreen[cursor.row]
        val actualCol = if ((rowObj.getAttrs(targetCol) and CellAttr.WIDE_CONTINUATION) != 0 && targetCol > 0) {
            targetCol - 1
        } else {
            targetCol
        }
        rowObj.appendCombining(actualCol, combiningCp)
        markDirty()
    }

    private fun clearBrokenWideCell(rowObj: TerminalRow, col: Int) {
        if (col !in 0 until cols) return
        val a = rowObj.getAttrs(col)
        if ((a and CellAttr.WIDE_LEAD) != 0 && col + 1 < cols) {
            rowObj.clearRange(col, col + 2, pen.bg)
        } else if ((a and CellAttr.WIDE_CONTINUATION) != 0 && col - 1 >= 0) {
            rowObj.clearRange(col - 1, col + 1, pen.bg)
        }
    }

    fun carriageReturn() {
        cursor.col = 0
        cursor.pendingWrap = false
        markDirty()
    }

    fun lineFeed() {
        cursor.pendingWrap = false
        lineFeedInternal(wrapped = false)
        markDirty()
    }

    private fun lineFeedInternal(wrapped: Boolean) {
        if (cursor.row == scrollBottom) {
            scrollUp(1)
            activeScreen[cursor.row].isWrapped = wrapped
        } else if (cursor.row < rows - 1) {
            cursor.row++
            activeScreen[cursor.row].isWrapped = wrapped
        }
    }

    fun reverseIndex() {
        cursor.pendingWrap = false
        if (cursor.row == scrollTop) {
            scrollDown(1)
        } else if (cursor.row > 0) {
            cursor.row--
        }
        markDirty()
    }

    fun backspace() {
        cursor.pendingWrap = false
        if (cursor.col > 0) {
            cursor.col--
            markDirty()
        }
    }

    fun tab() {
        cursor.pendingWrap = false
        val nextStop = ((cursor.col / 8) + 1) * 8
        cursor.col = nextStop.coerceAtMost(cols - 1)
        markDirty()
    }

    fun setCursorPosition(row1Based: Int, col1Based: Int) {
        cursor.pendingWrap = false
        val minRow = if (originMode) scrollTop else 0
        val maxRow = if (originMode) scrollBottom else rows - 1
        val targetRow = (minRow + (row1Based - 1)).coerceIn(minRow, maxRow)
        val targetCol = (col1Based - 1).coerceIn(0, cols - 1)
        cursor.row = targetRow
        cursor.col = targetCol
        markDirty()
    }

    fun moveCursorUp(n: Int) {
        cursor.pendingWrap = false
        val minRow = if (cursor.row >= scrollTop) scrollTop else 0
        cursor.row = (cursor.row - n.coerceAtLeast(1)).coerceAtLeast(minRow)
        markDirty()
    }

    fun moveCursorDown(n: Int) {
        cursor.pendingWrap = false
        val maxRow = if (cursor.row <= scrollBottom) scrollBottom else rows - 1
        cursor.row = (cursor.row + n.coerceAtLeast(1)).coerceAtMost(maxRow)
        markDirty()
    }

    fun moveCursorForward(n: Int) {
        cursor.pendingWrap = false
        cursor.col = (cursor.col + n.coerceAtLeast(1)).coerceAtMost(cols - 1)
        markDirty()
    }

    fun moveCursorBackward(n: Int) {
        cursor.pendingWrap = false
        cursor.col = (cursor.col - n.coerceAtLeast(1)).coerceAtLeast(0)
        markDirty()
    }

    fun setCursorCol(col1Based: Int) {
        cursor.pendingWrap = false
        cursor.col = (col1Based - 1).coerceIn(0, cols - 1)
        markDirty()
    }

    fun setCursorRow(row1Based: Int) {
        cursor.pendingWrap = false
        cursor.row = (row1Based - 1).coerceIn(0, rows - 1)
        markDirty()
    }

    fun setScrollRegion(top1Based: Int, bottom1Based: Int) {
        val top = (top1Based - 1).coerceIn(0, rows - 1)
        val bottom = (if (bottom1Based <= 0) rows else bottom1Based) - 1
        val clampedBottom = bottom.coerceIn(0, rows - 1)
        if (top < clampedBottom) {
            scrollTop = top
            scrollBottom = clampedBottom
        } else {
            scrollTop = 0
            scrollBottom = rows - 1
        }
        setCursorPosition(1, 1)
    }

    fun scrollUp(lines: Int) {
        val screen = activeScreen
        val count = lines.coerceAtLeast(1)
        val regionHeight = scrollBottom - scrollTop + 1
        val actual = count.coerceAtMost(regionHeight)
        val pushToScrollback = (!isAlternateScreen && scrollTop == 0 && scrollBottom == rows - 1)

        repeat(actual) {
            val recycled = screen[scrollTop]
            if (pushToScrollback) {
                pushScrollbackRow(recycled)
            }
            for (r in scrollTop until scrollBottom) {
                screen[r] = screen[r + 1]
            }
            recycled.clear(pen.bg)
            screen[scrollBottom] = recycled
        }
        if (pushToScrollback && scrollOffset > 0) {
            scrollOffset = (scrollOffset + actual).coerceAtMost(scrollbackSize)
        }
        markDirty()
    }

    fun scrollDown(lines: Int) {
        val screen = activeScreen
        val count = lines.coerceAtLeast(1)
        val regionHeight = scrollBottom - scrollTop + 1
        val actual = count.coerceAtMost(regionHeight)

        repeat(actual) {
            val recycled = screen[scrollBottom]
            for (r in scrollBottom downTo scrollTop + 1) {
                screen[r] = screen[r - 1]
            }
            recycled.clear(pen.bg)
            screen[scrollTop] = recycled
        }
        markDirty()
    }

    private fun pushScrollbackRow(row: TerminalRow) {
        if (maxScrollback <= 0) return
        val writeIdx = if (scrollbackSize < maxScrollback) {
            (scrollbackHead + scrollbackSize) % maxScrollback
        } else {
            val idx = scrollbackHead
            scrollbackHead = (scrollbackHead + 1) % maxScrollback
            idx
        }
        val slot = scrollbackRing[writeIdx] ?: TerminalRow(cols).also { scrollbackRing[writeIdx] = it }
        slot.copyFrom(row)
        if (scrollbackSize < maxScrollback) {
            scrollbackSize++
        }
    }

    fun eraseInDisplay(mode: Int) {
        cursor.pendingWrap = false
        val screen = activeScreen
        when (mode) {
            0 -> {
                eraseInLine(0)
                for (r in cursor.row + 1 until rows) {
                    screen[r].clear(pen.bg)
                }
            }
            1 -> {
                for (r in 0 until cursor.row) {
                    screen[r].clear(pen.bg)
                }
                eraseInLine(1)
            }
            2 -> {
                for (r in 0 until rows) {
                    screen[r].clear(pen.bg)
                }
            }
            3 -> {
                if (!isAlternateScreen) {
                    scrollbackHead = 0
                    scrollbackSize = 0
                    scrollOffset = 0
                }
            }
        }
        markDirty()
    }

    fun eraseInLine(mode: Int) {
        cursor.pendingWrap = false
        val rowObj = activeScreen[cursor.row]
        when (mode) {
            0 -> {
                clearBrokenWideCell(rowObj, cursor.col)
                rowObj.clearRange(cursor.col, cols, pen.bg)
            }
            1 -> {
                clearBrokenWideCell(rowObj, cursor.col)
                rowObj.clearRange(0, cursor.col + 1, pen.bg)
            }
            2 -> rowObj.clear(pen.bg)
        }
        markDirty()
    }

    fun eraseChars(count: Int) {
        cursor.pendingWrap = false
        val rowObj = activeScreen[cursor.row]
        val end = (cursor.col + count.coerceAtLeast(1)).coerceAtMost(cols)
        clearBrokenWideCell(rowObj, cursor.col)
        if (end < cols) clearBrokenWideCell(rowObj, end)
        rowObj.clearRange(cursor.col, end, pen.bg)
        markDirty()
    }

    fun insertChars(count: Int) {
        cursor.pendingWrap = false
        val rowObj = activeScreen[cursor.row]
        clearBrokenWideCell(rowObj, cursor.col)
        rowObj.insertBlankCells(cursor.col, count.coerceAtLeast(1), pen.bg)
        markDirty()
    }

    fun deleteChars(count: Int) {
        cursor.pendingWrap = false
        val rowObj = activeScreen[cursor.row]
        clearBrokenWideCell(rowObj, cursor.col)
        rowObj.deleteCells(cursor.col, count.coerceAtLeast(1), pen.bg)
        markDirty()
    }

    fun insertLines(count: Int) {
        cursor.pendingWrap = false
        if (cursor.row !in scrollTop..scrollBottom) return
        val screen = activeScreen
        val actual = count.coerceAtLeast(1).coerceAtMost(scrollBottom - cursor.row + 1)
        repeat(actual) {
            val recycled = screen[scrollBottom]
            for (r in scrollBottom downTo cursor.row + 1) {
                screen[r] = screen[r - 1]
            }
            recycled.clear(pen.bg)
            screen[cursor.row] = recycled
        }
        markDirty()
    }

    fun deleteLines(count: Int) {
        cursor.pendingWrap = false
        if (cursor.row !in scrollTop..scrollBottom) return
        val screen = activeScreen
        val actual = count.coerceAtLeast(1).coerceAtMost(scrollBottom - cursor.row + 1)
        repeat(actual) {
            val recycled = screen[cursor.row]
            for (r in cursor.row until scrollBottom) {
                screen[r] = screen[r + 1]
            }
            recycled.clear(pen.bg)
            screen[scrollBottom] = recycled
        }
        markDirty()
    }

    fun saveCursor() {
        savedCursor = cursor.copyState()
        savedPen = pen
    }

    fun restoreCursor() {
        savedCursor?.let {
            cursor.col = it.col.coerceIn(0, cols - 1)
            cursor.row = it.row.coerceIn(0, rows - 1)
            cursor.visible = it.visible
            cursor.shape = it.shape
            cursor.pendingWrap = false
        }
        savedPen?.let { pen = it }
        markDirty()
    }

    fun reset() {
        isAlternateScreen = false
        for (r in 0 until rows) {
            primaryScreen[r].clear()
            alternateScreen[r].clear()
        }
        cursor.col = 0
        cursor.row = 0
        cursor.visible = true
        cursor.pendingWrap = false
        pen = PenStyle.DEFAULT
        scrollTop = 0
        scrollBottom = rows - 1
        autoWrapMode = true
        applicationCursorKeys = false
        originMode = false
        bracketedPasteMode = false
        mouseTrackingMode = MouseTrackingMode.NONE
        sgrMouseMode = false
        synchronizedOutput = false
        activeHyperlink = null
        scrollOffset = 0
        markDirty()
    }

    /**
     * 窗口尺寸变化：
     * - 备用屏按标准裁切/补空（不做 Reflow）；
     * - 主屏在列宽变化时执行软换行 Reflow（参考 xterm.js BufferReflow），合并 `isWrapped` 逻辑行并同步修正光标。
     */
    fun resize(newCols: Int, newRows: Int) {
        val targetCols = newCols.coerceAtLeast(2)
        val targetRows = newRows.coerceAtLeast(1)
        if (targetCols == cols && targetRows == rows) return

        // 备用屏始终做简单 resize
        alternateScreen = Array(targetRows) { r ->
            if (r < alternateScreen.size) alternateScreen[r].also { it.resize(targetCols) } else TerminalRow(targetCols)
        }

        if (!isAlternateScreen && targetCols != cols) {
            reflowPrimaryBuffer(targetCols, targetRows)
        } else {
            val oldPrimary = primaryScreen
            primaryScreen = Array(targetRows) { r ->
                if (r < oldPrimary.size) oldPrimary[r].also { it.resize(targetCols) } else TerminalRow(targetCols)
            }
            cols = targetCols
            rows = targetRows
            cursor.col = cursor.col.coerceIn(0, cols - 1)
            cursor.row = cursor.row.coerceIn(0, rows - 1)
        }

        scrollTop = 0
        scrollBottom = rows - 1
        cursor.pendingWrap = false
        scrollOffset = scrollOffset.coerceIn(0, scrollbackSize)
        markDirty()
    }

    /** 参考 xterm.js BufferReflow：按软换行重排主屏（Scrollback + Screen）并精确追踪光标 */
    private fun reflowPrimaryBuffer(newCols: Int, newRows: Int) {
        val oldCursorAbsRow = scrollbackSize + cursor.row
        val oldCursorCol = cursor.col

        // 确定主屏中需要参与重排的最后一行（不丢弃光标所在行）
        var lastUsedScreenRow = cursor.row
        for (r in rows - 1 downTo cursor.row + 1) {
            if (!isRowEmpty(primaryScreen[r])) {
                lastUsedScreenRow = r
                break
            }
        }
        val totalOldRows = scrollbackSize + lastUsedScreenRow + 1

        // 逐逻辑行（由相邻 isWrapped=true 物理行拼接）重新折行
        val reflowed = ArrayList<TerminalRow>(totalOldRows)
        var newCursorAbsRow = 0
        var newCursorCol = 0

        data class CellData(val cp: Int, val fg: Int, val bg: Int, val attrs: Int, val grapheme: String?)

        var r = 0
        while (r < totalOldRows) {
            val logicalStart = r
            var logicalEnd = r
            while (logicalEnd + 1 < totalOldRows && getPrimaryAbsoluteRow(logicalEnd + 1).isWrapped) {
                logicalEnd++
            }

            // 收集逻辑行所有有效单元格，同时记录光标在逻辑行中的偏移
            val cells = ArrayList<CellData>()
            var cursorLogicalOffset = -1
            for (pr in logicalStart..logicalEnd) {
                val rowObj = getPrimaryAbsoluteRow(pr)
                val isLastPhysical = (pr == logicalEnd)
                val limit = if (isLastPhysical) trimmedLength(rowObj) else rowObj.cols
                if (pr == oldCursorAbsRow) {
                    cursorLogicalOffset = cells.size + oldCursorCol.coerceAtMost(limit)
                }
                for (c in 0 until limit) {
                    val a = rowObj.getAttrs(c)
                    // 跳过软换行前因宽字符放不下而在行尾留下的单个空格
                    if (!isLastPhysical && c == rowObj.cols - 1 && rowObj.getCodePoint(c) == TerminalRow.SPACE &&
                        a == 0 && rowObj.getBg(c).isDefault
                    ) {
                        continue
                    }
                    cells += CellData(rowObj.getCodePoint(c), rowObj.getFg(c).packed, rowObj.getBg(c).packed, a, rowObj.getGrapheme(c))
                }
            }

            // 按 newCols 拆分为新物理行
            var currentRow = TerminalRow(newCols)
            currentRow.isWrapped = false
            var colIdx = 0
            var cellIdx = 0

            if (cells.isEmpty()) {
                if (cursorLogicalOffset >= 0) {
                    newCursorAbsRow = reflowed.size
                    newCursorCol = 0
                }
                reflowed += currentRow
            } else {
                while (cellIdx < cells.size) {
                    val cell = cells[cellIdx]
                    if ((cell.attrs and CellAttr.WIDE_CONTINUATION) != 0) {
                        cellIdx++
                        continue
                    }
                    val isWide = (cell.attrs and CellAttr.WIDE_LEAD) != 0
                    val width = if (isWide) 2 else 1

                    if (colIdx + width > newCols) {
                        reflowed += currentRow
                        currentRow = TerminalRow(newCols)
                        currentRow.isWrapped = true
                        colIdx = 0
                    }

                    if (cursorLogicalOffset == cellIdx) {
                        newCursorAbsRow = reflowed.size
                        newCursorCol = colIdx
                    }

                    val style = PenStyle(TerminalColor(cell.fg), TerminalColor(cell.bg), cell.attrs and CellAttr.SGR_MASK)
                    if (isWide) {
                        currentRow.setCell(colIdx, cell.cp, style, CellAttr.WIDE_LEAD)
                        if (cell.grapheme != null) {
                            currentRow.appendCombining(colIdx, 0) // preserve grapheme via direct copy if needed
                        }
                        if (colIdx + 1 < newCols) {
                            currentRow.setCell(colIdx + 1, TerminalRow.SPACE, style, CellAttr.WIDE_CONTINUATION)
                        }
                        colIdx += 2
                        cellIdx += 2
                    } else {
                        currentRow.setCell(colIdx, cell.cp, style)
                        colIdx += 1
                        cellIdx += 1
                    }
                }
                if (cursorLogicalOffset >= cells.size) {
                    newCursorAbsRow = reflowed.size
                    newCursorCol = colIdx.coerceAtMost(newCols - 1)
                }
                reflowed += currentRow
            }

            r = logicalEnd + 1
        }

        // 重建 Scrollback 与 PrimaryScreen
        cols = newCols
        rows = newRows
        scrollbackHead = 0
        scrollbackSize = 0

        val overflowCount = (reflowed.size - newRows).coerceAtLeast(0)
        val keepScrollback = overflowCount.coerceAtMost(maxScrollback)
        val dropCount = overflowCount - keepScrollback

        for (i in 0 until keepScrollback) {
            scrollbackRing[i] = reflowed[dropCount + i]
        }
        scrollbackSize = keepScrollback

        primaryScreen = Array(newRows) { i ->
            val idx = overflowCount + i
            if (idx < reflowed.size) reflowed[idx] else TerminalRow(newCols)
        }

        val adjustedCursorAbs = (newCursorAbsRow - dropCount).coerceAtLeast(0)
        cursor.row = (adjustedCursorAbs - scrollbackSize).coerceIn(0, newRows - 1)
        cursor.col = newCursorCol.coerceIn(0, newCols - 1)
    }

    private fun getPrimaryAbsoluteRow(absRow: Int): TerminalRow {
        return if (absRow < scrollbackSize) {
            scrollbackRing[(scrollbackHead + absRow) % maxScrollback] ?: TerminalRow(cols)
        } else {
            primaryScreen[absRow - scrollbackSize]
        }
    }

    private fun isRowEmpty(row: TerminalRow): Boolean = trimmedLength(row) == 0

    private fun trimmedLength(row: TerminalRow): Int {
        for (c in row.cols - 1 downTo 0) {
            if (row.getCodePoint(c) != TerminalRow.SPACE || !row.getBg(c).isDefault || row.getAttrs(c) != 0) {
                return c + 1
            }
        }
        return 0
    }

    fun scrollViewportBy(deltaLines: Int) {
        lock.withLock {
            if (isAlternateScreen) return
            scrollOffset = (scrollOffset + deltaLines).coerceIn(0, scrollbackSize)
            markDirty()
        }
    }

    fun setScrollOffset(offset: Int) {
        lock.withLock {
            if (isAlternateScreen) return
            val clamped = offset.coerceIn(0, scrollbackSize)
            if (scrollOffset != clamped) {
                scrollOffset = clamped
                markDirty()
            }
        }
    }

    fun resetViewportScroll() {
        lock.withLock {
            if (scrollOffset != 0) {
                scrollOffset = 0
                markDirty()
            }
        }
    }

    /** 将指定绝对行滚动到视口中央（用于历史搜索跳转） */
    fun scrollToAbsoluteRow(targetAbsRow: Int) {
        lock.withLock {
            if (isAlternateScreen) return
            val desiredTop = (targetAbsRow - rows / 2).coerceIn(0, scrollbackSize)
            scrollOffset = (scrollbackSize - desiredTop).coerceIn(0, scrollbackSize)
            markDirty()
        }
    }

    fun getAbsoluteRow(absRow: Int): TerminalRow? {
        if (isAlternateScreen) {
            return if (absRow in 0 until rows) alternateScreen[absRow] else null
        }
        if (absRow < 0 || absRow >= scrollbackSize + rows) return null
        return if (absRow < scrollbackSize) {
            val ringIdx = (scrollbackHead + absRow) % maxScrollback
            scrollbackRing[ringIdx]
        } else {
            primaryScreen[absRow - scrollbackSize]
        }
    }

    fun getScreenRow(row: Int): TerminalRow = activeScreen[row]

    fun captureViewportSnapshot(): ViewportSnapshot = lock.withLock {
        val sbSize = if (isAlternateScreen) 0 else scrollbackSize
        val totalLines = sbSize + rows
        val clampedOffset = if (isAlternateScreen) 0 else scrollOffset.coerceIn(0, sbSize)
        val topAbsRow = (sbSize - clampedOffset).coerceAtLeast(0)
        val rowSnapshots = Array(rows) { i ->
            val r = getAbsoluteRow(topAbsRow + i)
            r?.snapshot() ?: TerminalRow(cols).snapshot()
        }
        ViewportSnapshot(
            cols = cols,
            rows = rows,
            topAbsRow = topAbsRow,
            totalLines = totalLines,
            scrollOffset = clampedOffset,
            scrollbackSize = sbSize,
            isAlternateScreen = isAlternateScreen,
            cursor = cursor.copyState(),
            windowTitle = windowTitle,
            generation = dirtyGeneration,
            lines = rowSnapshots,
        )
    }

    /** 双击选词边界查找（参考 xterm.js SelectionService 分隔符规则） */
    fun findWordBounds(absRow: Int, col: Int): Pair<Int, Int>? = lock.withLock {
        val rowObj = getAbsoluteRow(absRow) ?: return null
        if (col !in 0 until rowObj.cols) return null
        var targetCol = col
        if ((rowObj.getAttrs(targetCol) and CellAttr.WIDE_CONTINUATION) != 0 && targetCol > 0) {
            targetCol--
        }
        val cp = rowObj.getCodePoint(targetCol)
        if (isWordSeparator(cp)) return targetCol to targetCol

        var start = targetCol
        while (start > 0) {
            val prev = if ((rowObj.getAttrs(start - 1) and CellAttr.WIDE_CONTINUATION) != 0 && start - 2 >= 0) {
                start - 2
            } else {
                start - 1
            }
            if (isWordSeparator(rowObj.getCodePoint(prev))) break
            start = prev
        }

        var end = targetCol
        if ((rowObj.getAttrs(end) and CellAttr.WIDE_LEAD) != 0 && end + 1 < rowObj.cols) {
            end++
        }
        while (end + 1 < rowObj.cols) {
            val next = end + 1
            if (isWordSeparator(rowObj.getCodePoint(next))) break
            end = if ((rowObj.getAttrs(next) and CellAttr.WIDE_LEAD) != 0 && next + 1 < rowObj.cols) {
                next + 1
            } else {
                next
            }
        }
        start to end
    }

    private fun isWordSeparator(cp: Int): Boolean {
        return cp == 0x20 || cp == 0 || cp in WORD_SEPARATORS
    }

    fun extractText(startAbsRow: Int, startCol: Int, endAbsRow: Int, endCol: Int): String = lock.withLock {
        val sbSize = if (isAlternateScreen) 0 else scrollbackSize
        val totalLines = sbSize + rows
        if (totalLines == 0) return ""

        var r1 = startAbsRow.coerceIn(0, totalLines - 1)
        var c1 = startCol.coerceIn(0, cols - 1)
        var r2 = endAbsRow.coerceIn(0, totalLines - 1)
        var c2 = endCol.coerceIn(0, cols - 1)
        if (r1 > r2 || (r1 == r2 && c1 > c2)) {
            val tr = r1; r1 = r2; r2 = tr
            val tc = c1; c1 = c2; c2 = tc
        }

        val sb = StringBuilder()
        for (r in r1..r2) {
            val rowObj = getAbsoluteRow(r) ?: continue
            val fromCol = if (r == r1) c1 else 0
            val toCol = if (r == r2) c2 else (rowObj.cols - 1)
            val lineBuilder = StringBuilder()
            for (c in fromCol..toCol.coerceAtMost(rowObj.cols - 1)) {
                val a = rowObj.getAttrs(c)
                if ((a and CellAttr.WIDE_CONTINUATION) != 0) continue
                val g = rowObj.getGrapheme(c)
                if (g != null) lineBuilder.append(g) else lineBuilder.appendCodePoint(rowObj.getCodePoint(c))
            }
            var end = lineBuilder.length
            val joinsNext = r < r2 && (getAbsoluteRow(r + 1)?.isWrapped == true)
            if (!joinsNext) {
                while (end > 0 && lineBuilder[end - 1] == ' ') end--
            }
            sb.append(lineBuilder, 0, end)
            if (r < r2 && !joinsNext) {
                sb.append('\n')
            }
        }
        sb.toString()
    }

    companion object {
        private val WORD_SEPARATORS = setOf(
            '('.code, ')'.code, '['.code, ']'.code, '{'.code, '}'.code,
            '<'.code, '>'.code, '\''.code, '"'.code, '`'.code,
            ','.code, ';'.code, '|'.code, '&'.code, '='.code,
        )
    }
}

class ViewportSnapshot(
    val cols: Int,
    val rows: Int,
    val topAbsRow: Int,
    val totalLines: Int,
    val scrollOffset: Int,
    val scrollbackSize: Int,
    val isAlternateScreen: Boolean,
    val cursor: CursorState,
    val windowTitle: String,
    val generation: Long,
    val lines: Array<RowSnapshot>,
)
