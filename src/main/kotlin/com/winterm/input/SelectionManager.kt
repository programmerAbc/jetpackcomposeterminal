package com.winterm.input

/**
 * 终端选区（按绝对行号 + 列号，均包含起止点）。
 */
data class SelectionRange(
    val startAbsRow: Int,
    val startCol: Int,
    val endAbsRow: Int,
    val endCol: Int,
) {
    fun normalized(): SelectionRange {
        return if (startAbsRow < endAbsRow || (startAbsRow == endAbsRow && startCol <= endCol)) {
            this
        } else {
            SelectionRange(endAbsRow, endCol, startAbsRow, startCol)
        }
    }
}

class SelectionManager {
    var selection: SelectionRange? = null
        private set

    private var anchorAbsRow: Int = 0
    private var anchorCol: Int = 0
    private var isDragging: Boolean = false

    fun startDrag(absRow: Int, col: Int) {
        anchorAbsRow = absRow
        anchorCol = col
        isDragging = true
        selection = null
    }

    fun updateDrag(absRow: Int, col: Int) {
        if (!isDragging) return
        selection = SelectionRange(anchorAbsRow, anchorCol, absRow, col)
    }

    fun endDrag() {
        isDragging = false
    }

    fun selectLine(absRow: Int, cols: Int) {
        isDragging = false
        selection = SelectionRange(absRow, 0, absRow, (cols - 1).coerceAtLeast(0))
    }

    fun selectWord(absRow: Int, startCol: Int, endCol: Int) {
        isDragging = false
        selection = SelectionRange(absRow, startCol, absRow, endCol)
    }

    fun clear() {
        isDragging = false
        selection = null
    }
}
