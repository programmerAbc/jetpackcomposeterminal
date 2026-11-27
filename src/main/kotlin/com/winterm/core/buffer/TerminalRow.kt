package com.winterm.core.buffer

import com.winterm.core.model.CellAttr
import com.winterm.core.model.PenStyle
import com.winterm.core.model.TerminalColor
import java.util.concurrent.atomic.AtomicLong

/**
 * 终端单行数据结构（SoA 原始数组布局，零单元格对象分配）：
 * - codePoints: Unicode 码点（空格为 0x20）
 * - fg / bg: 紧凑 32-bit TerminalColor.packed
 * - attrs: 16-bit CellAttr 标志位
 * - graphemes: 稀疏侧表，仅在遇到多码点组合字符/Emoji（如 ZWJ、变体选择符）时按需分配
 * - version: 行级版本号，任何内容改动均递增，供 RowRenderCache 做 O(1) 脏检查
 */
class TerminalRow(cols: Int) {
    var cols: Int = cols
        private set

    var codePoints: IntArray = IntArray(cols) { SPACE }
        private set
    var fg: IntArray = IntArray(cols) { TerminalColor.DEFAULT.packed }
        private set
    var bg: IntArray = IntArray(cols) { TerminalColor.DEFAULT.packed }
        private set
    var attrs: ShortArray = ShortArray(cols)
        private set

    private var graphemes: MutableMap<Int, String>? = null
    private var hyperlinks: MutableMap<Int, String>? = null

    /** 该行是否由上一行软换行延续而来（用于 Phase 2 Reflow 与复制合并） */
    var isWrapped: Boolean = false

    /** 每次内容修改分配全局唯一单调版本号，避免滚屏/备用屏切换后 RowRenderCache 误命中旧行 */
    var version: Long = nextGlobalVersion()
        private set

    fun markDirty() {
        version = nextGlobalVersion()
    }

    fun getCodePoint(col: Int): Int = codePoints[col]
    fun getFg(col: Int): TerminalColor = TerminalColor(fg[col])
    fun getBg(col: Int): TerminalColor = TerminalColor(bg[col])
    fun getAttrs(col: Int): Int = attrs[col].toInt() and 0xFFFF

    fun getGrapheme(col: Int): String? {
        if ((getAttrs(col) and CellAttr.HAS_GRAPHEME) == 0) return null
        return graphemes?.get(col)
    }

    fun getHyperlink(col: Int): String? = hyperlinks?.get(col)

    fun setCell(col: Int, codePoint: Int, style: PenStyle, extraAttrs: Int = 0, hyperlink: String? = null) {
        if (col !in 0 until cols) return
        codePoints[col] = codePoint
        fg[col] = style.fg.packed
        bg[col] = style.bg.packed
        attrs[col] = ((style.attrs and CellAttr.SGR_MASK) or extraAttrs).toShort()
        if ((extraAttrs and CellAttr.HAS_GRAPHEME) == 0) {
            graphemes?.remove(col)
        }
        if (hyperlink != null) {
            val map = hyperlinks ?: HashMap<Int, String>(4).also { hyperlinks = it }
            map[col] = hyperlink
        } else {
            hyperlinks?.remove(col)
        }
        markDirty()
    }

    fun appendCombining(col: Int, combiningCodePoint: Int) {
        if (col !in 0 until cols) return
        val existing = getGrapheme(col) ?: String(Character.toChars(codePoints[col]))
        val updated = existing + String(Character.toChars(combiningCodePoint))
        val map = graphemes ?: HashMap<Int, String>(4).also { graphemes = it }
        map[col] = updated
        attrs[col] = (getAttrs(col) or CellAttr.HAS_GRAPHEME).toShort()
        markDirty()
    }

    fun clearRange(startCol: Int, endColExclusive: Int, fillBg: TerminalColor = TerminalColor.DEFAULT) {
        val from = startCol.coerceIn(0, cols)
        val to = endColExclusive.coerceIn(from, cols)
        if (from >= to) return
        val bgPacked = fillBg.packed
        for (c in from until to) {
            codePoints[c] = SPACE
            fg[c] = TerminalColor.DEFAULT.packed
            bg[c] = bgPacked
            attrs[c] = 0
            graphemes?.remove(c)
            hyperlinks?.remove(c)
        }
        markDirty()
    }

    fun clear(fillBg: TerminalColor = TerminalColor.DEFAULT) {
        clearRange(0, cols, fillBg)
        isWrapped = false
    }

    fun copyFrom(other: TerminalRow) {
        if (cols != other.cols) {
            resize(other.cols)
        }
        other.codePoints.copyInto(codePoints)
        other.fg.copyInto(fg)
        other.bg.copyInto(bg)
        other.attrs.copyInto(attrs)
        val otherG = other.graphemes
        graphemes = if (otherG.isNullOrEmpty()) null else HashMap(otherG)
        val otherH = other.hyperlinks
        hyperlinks = if (otherH.isNullOrEmpty()) null else HashMap(otherH)
        isWrapped = other.isWrapped
        markDirty()
    }

    fun insertBlankCells(col: Int, count: Int, fillBg: TerminalColor = TerminalColor.DEFAULT) {
        if (col !in 0 until cols || count <= 0) return
        val shift = count.coerceAtMost(cols - col)
        for (c in cols - 1 downTo col + shift) {
            val src = c - shift
            codePoints[c] = codePoints[src]
            fg[c] = fg[src]
            bg[c] = bg[src]
            attrs[c] = attrs[src]
            val g = graphemes?.get(src)
            if (g != null) {
                graphemes!![c] = g
            } else {
                graphemes?.remove(c)
            }
        }
        clearRange(col, col + shift, fillBg)
        // 如果右边界把宽字符截成半格，清空孤立主格
        if (cols > 0 && (getAttrs(cols - 1) and CellAttr.WIDE_LEAD) != 0) {
            clearRange(cols - 1, cols, fillBg)
        }
        markDirty()
    }

    fun deleteCells(col: Int, count: Int, fillBg: TerminalColor = TerminalColor.DEFAULT) {
        if (col !in 0 until cols || count <= 0) return
        val shift = count.coerceAtMost(cols - col)
        for (c in col until cols - shift) {
            val src = c + shift
            codePoints[c] = codePoints[src]
            fg[c] = fg[src]
            bg[c] = bg[src]
            attrs[c] = attrs[src]
            val g = graphemes?.get(src)
            if (g != null) {
                graphemes!![c] = g
            } else {
                graphemes?.remove(c)
            }
        }
        clearRange(cols - shift, cols, fillBg)
        // 如果左边界留下了孤立延续格，清空它
        if ((getAttrs(col) and CellAttr.WIDE_CONTINUATION) != 0) {
            clearRange(col, col + 1, fillBg)
        }
        markDirty()
    }

    fun resize(newCols: Int) {
        if (newCols == cols) return
        val copyLen = minOf(cols, newCols)
        codePoints = IntArray(newCols) { i -> if (i < copyLen) codePoints[i] else SPACE }
        fg = IntArray(newCols) { i -> if (i < copyLen) fg[i] else TerminalColor.DEFAULT.packed }
        bg = IntArray(newCols) { i -> if (i < copyLen) bg[i] else TerminalColor.DEFAULT.packed }
        attrs = ShortArray(newCols) { i -> if (i < copyLen) attrs[i] else 0 }
        graphemes?.entries?.removeIf { it.key >= newCols }
        cols = newCols
        if (cols > 0 && (getAttrs(cols - 1) and CellAttr.WIDE_LEAD) != 0) {
            clearRange(cols - 1, cols)
        }
        markDirty()
    }

    /** 提取该行纯文本（自动跳过宽字符延续格并裁剪尾部空白） */
    fun toPlainText(trimTrailingSpaces: Boolean = true): String {
        val sb = StringBuilder(cols)
        for (c in 0 until cols) {
            val a = getAttrs(c)
            if ((a and CellAttr.WIDE_CONTINUATION) != 0) continue
            val g = getGrapheme(c)
            if (g != null) {
                sb.append(g)
            } else {
                sb.appendCodePoint(codePoints[c])
            }
        }
        if (!trimTrailingSpaces) return sb.toString()
        var end = sb.length
        while (end > 0 && sb[end - 1] == ' ') {
            end--
        }
        return sb.substring(0, end)
    }

    /** 生成只读快照副本供渲染线程无锁绘制 */
    fun snapshot(): RowSnapshot {
        return RowSnapshot(
            cols = cols,
            version = version,
            codePoints = codePoints.copyOf(),
            fg = fg.copyOf(),
            bg = bg.copyOf(),
            attrs = attrs.copyOf(),
            graphemes = graphemes?.let { HashMap(it) },
            isWrapped = isWrapped,
        )
    }

    companion object {
        const val SPACE: Int = 0x20
        private val GLOBAL_VERSION = AtomicLong(1L)
        fun nextGlobalVersion(): Long = GLOBAL_VERSION.incrementAndGet()
    }
}

/**
 * 不可变行快照：供 UI 渲染线程消费，与后台 PTY 读线程彻底隔离。
 */
class RowSnapshot(
    val cols: Int,
    val version: Long,
    val codePoints: IntArray,
    val fg: IntArray,
    val bg: IntArray,
    val attrs: ShortArray,
    val graphemes: Map<Int, String>?,
    val isWrapped: Boolean,
) {
    fun getAttrs(col: Int): Int = attrs[col].toInt() and 0xFFFF
    fun getFg(col: Int): TerminalColor = TerminalColor(fg[col])
    fun getBg(col: Int): TerminalColor = TerminalColor(bg[col])
    fun getGrapheme(col: Int): String? = if ((getAttrs(col) and CellAttr.HAS_GRAPHEME) != 0) graphemes?.get(col) else null
}
