package com.winterm.core.model

/**
 * 紧凑 16-bit 单元格属性位掩码：
 * 低 8 位为 SGR 视觉样式，高 8 位为网格排版标记（宽字符主格/延续格/多码点 Grapheme）。
 */
object CellAttr {
    const val NONE: Int = 0
    const val BOLD: Int = 1 shl 0
    const val DIM: Int = 1 shl 1
    const val ITALIC: Int = 1 shl 2
    const val UNDERLINE: Int = 1 shl 3
    const val INVERSE: Int = 1 shl 4
    const val HIDDEN: Int = 1 shl 5
    const val STRIKETHROUGH: Int = 1 shl 6
    const val CURLY_UNDERLINE: Int = 1 shl 7

    /** 占用 2 列的宽字符主格（左半格） */
    const val WIDE_LEAD: Int = 1 shl 8

    /** 宽字符延续格（右半格，渲染时跳过） */
    const val WIDE_CONTINUATION: Int = 1 shl 9

    /** 该格存储了多码点 Grapheme（实际字符串位于 TerminalRow 的稀疏侧表） */
    const val HAS_GRAPHEME: Int = 1 shl 10

    const val SGR_MASK: Int = 0x00FF
}

/**
 * 当前画笔样式（用于写入新字符或填充空单元格）。
 */
data class PenStyle(
    val fg: TerminalColor = TerminalColor.DEFAULT,
    val bg: TerminalColor = TerminalColor.DEFAULT,
    val attrs: Int = CellAttr.NONE,
) {
    companion object {
        val DEFAULT = PenStyle()
    }
}

enum class CursorShape {
    BLOCK,
    UNDERLINE,
    BAR,
}

data class CursorState(
    var col: Int = 0,
    var row: Int = 0,
    var visible: Boolean = true,
    var shape: CursorShape = CursorShape.BLOCK,
    /** DEC 延迟换行标记（Xenl）：写到最后一列时置 true，下一个可打印字符到来时才真正折行 */
    var pendingWrap: Boolean = false,
) {
    fun copyState(): CursorState = copy()
}
