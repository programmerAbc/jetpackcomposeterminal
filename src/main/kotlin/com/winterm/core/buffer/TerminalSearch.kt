package com.winterm.core.buffer

import com.winterm.core.model.CellAttr
import kotlin.concurrent.withLock

data class SearchMatch(
    val absRow: Int,
    val startCol: Int,
    val endColExclusive: Int,
)

/**
 * Scrollback 与当前屏全文搜索 + URL 识别工具（纯 Kotlin）。
 */
object TerminalSearch {

    private val URL_REGEX = Regex("""https?://[^\s<>"'`\])}>]+""")

    /** 在整个缓冲区（Scrollback + Screen）中执行大小写不敏感搜索 */
    fun search(buffer: TerminalBuffer, query: String, maxMatches: Int = 2000): List<SearchMatch> {
        if (query.isEmpty()) return emptyList()
        val needle = query.lowercase()
        val results = ArrayList<SearchMatch>()

        buffer.lock.withLock {
            val total = (if (buffer.isAlternateScreen) 0 else buffer.scrollbackSize) + buffer.rows
            for (absRow in 0 until total) {
                val row = buffer.getAbsoluteRow(absRow) ?: continue
                // 建立字符索引 → 列号映射（兼容宽字符占 2 列）
                val sb = StringBuilder(row.cols)
                val charToCol = IntArray(row.cols * 2)
                var len = 0
                for (c in 0 until row.cols) {
                    if ((row.getAttrs(c) and CellAttr.WIDE_CONTINUATION) != 0) continue
                    val cp = row.getCodePoint(c)
                    val charCount = Character.charCount(cp)
                    if (len + charCount <= charToCol.size) {
                        for (k in 0 until charCount) charToCol[len + k] = c
                    }
                    sb.appendCodePoint(cp)
                    len += charCount
                }
                val lineLower = sb.toString().lowercase()
                var idx = lineLower.indexOf(needle, 0)
                while (idx >= 0) {
                    val startCol = charToCol[idx]
                    val lastCharIdx = (idx + needle.length - 1).coerceAtMost(len - 1)
                    var endCol = charToCol[lastCharIdx] + 1
                    if (endCol < row.cols && (row.getAttrs(endCol) and CellAttr.WIDE_CONTINUATION) != 0) {
                        endCol++
                    }
                    results += SearchMatch(absRow, startCol, endCol)
                    if (results.size >= maxMatches) return results
                    idx = lineLower.indexOf(needle, idx + needle.length.coerceAtLeast(1))
                }
            }
        }
        return results
    }

    /** 检测指定绝对行、列位置是否命中 OSC 8 超链接或明文 HTTP/HTTPS URL */
    fun findUrlAt(buffer: TerminalBuffer, absRow: Int, col: Int): String? = buffer.lock.withLock {
        val row = buffer.getAbsoluteRow(absRow) ?: return null
        if (col in 0 until row.cols) {
            row.getHyperlink(col)?.let { return it }
        }
        val sb = StringBuilder(row.cols)
        val charToCol = IntArray(row.cols * 2)
        var len = 0
        for (c in 0 until row.cols) {
            if ((row.getAttrs(c) and CellAttr.WIDE_CONTINUATION) != 0) continue
            val cp = row.getCodePoint(c)
            val charCount = Character.charCount(cp)
            if (len + charCount <= charToCol.size) {
                for (k in 0 until charCount) charToCol[len + k] = c
            }
            sb.appendCodePoint(cp)
            len += charCount
        }
        val text = sb.toString()
        for (match in URL_REGEX.findAll(text)) {
            val startCol = charToCol[match.range.first]
            val endCol = charToCol[match.range.last.coerceAtMost(len - 1)]
            if (col in startCol..endCol) {
                return match.value.trimEnd('.', ',', ';', ')', ']')
            }
        }
        null
    }
}
