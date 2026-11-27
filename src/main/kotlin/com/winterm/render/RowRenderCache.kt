package com.winterm.render

import com.winterm.core.buffer.RowSnapshot
import com.winterm.core.model.CellAttr
import com.winterm.core.model.TerminalColor
import com.winterm.ui.TerminalTheme
import org.jetbrains.skia.Font
import org.jetbrains.skia.TextBlob
import java.io.Closeable

/**
 * 合并后的连续同色背景段（减少 Skia drawRect 调用次数）。
 */
internal data class BgSpan(
    val startCol: Int,
    val endColExclusive: Int,
    val argb: Int,
)

/**
 * 按同 Font + 同前景色分组后的 TextBlob 绘制段。
 */
internal class TextRun(
    val blob: TextBlob,
    val argb: Int,
) : Closeable {
    override fun close() {
        blob.close()
    }
}

/**
 * 下划线 / 波浪下划线 / 删除线装饰段。
 */
internal data class DecorationSpan(
    val startCol: Int,
    val endColExclusive: Int,
    val argb: Int,
    val underline: Boolean,
    val curlyUnderline: Boolean,
    val strikethrough: Boolean,
)

/**
 * 需要走 VectorGlyphs 矢量手绘的单元格。
 */
internal data class VectorGlyphCell(
    val col: Int,
    val codePoint: Int,
    val argb: Int,
)

/**
 * 多码点 Grapheme 单元格（如 ZWJ 组合 Emoji、带变体选择符符号），走 Skia TextLine Shaping 渲染。
 */
internal data class GraphemeCell(
    val col: Int,
    val text: String,
    val argb: Int,
    val font: Font,
)

internal class CachedRowVisual(
    val rowVersion: Long,
    val cols: Int,
    val bgSpans: List<BgSpan>,
    val textRuns: List<TextRun>,
    val vectorGlyphs: List<VectorGlyphCell>,
    val graphemeCells: List<GraphemeCell>,
    val decorations: List<DecorationSpan>,
) : Closeable {
    override fun close() {
        for (run in textRuns) run.close()
    }
}

/**
 * 固定容量 LRU 行级渲染缓存（仅缓存视口附近行，默认上限 256 行，防止 10,000 行 Scrollback 撑爆 Skia 堆外内存）。
 * 任意行内容变动会递增 `row.version`，缓存 O(1) 判定命中或重建。
 */
internal class RowRenderCache(
    private val maxEntries: Int = 256,
) : Closeable {

    private val lru = object : LinkedHashMap<Int, CachedRowVisual>(maxEntries + 16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, CachedRowVisual>?): Boolean {
            if (size > maxEntries) {
                eldest?.value?.close()
                return true
            }
            return false
        }
    }

    fun getOrBuild(
        absRow: Int,
        row: RowSnapshot,
        fontManager: FontManager,
        theme: TerminalTheme,
    ): CachedRowVisual {
        val existing = lru[absRow]
        if (existing != null && existing.rowVersion == row.version && existing.cols == row.cols) {
            return existing
        }
        existing?.close()
        val built = buildRowVisual(row, fontManager, theme)
        lru[absRow] = built
        return built
    }

    fun clear() {
        for (v in lru.values) v.close()
        lru.clear()
    }

    override fun close() {
        clear()
    }

    private fun buildRowVisual(
        row: RowSnapshot,
        fontManager: FontManager,
        theme: TerminalTheme,
    ): CachedRowVisual {
        val cols = row.cols
        val defaultBgArgb = theme.backgroundArgb
        val defaultFgArgb = theme.foregroundArgb
        val cellWidth = fontManager.cellWidth

        val bgSpans = mutableListOf<BgSpan>()
        val vectorGlyphs = mutableListOf<VectorGlyphCell>()
        val graphemeCells = mutableListOf<GraphemeCell>()
        val decorations = mutableListOf<DecorationSpan>()

        // 1. 合并非默认背景色块 + 收集下划线/删除线
        var bgStart = -1
        var bgColor = 0

        // 2. 按 (Font, fgArgb) 分组构建 TextBlob
        data class RunKey(val font: Font, val argb: Int)
        class RunBuilder {
            val glyphs = mutableListOf<Short>()
            val xpos = mutableListOf<Float>()
        }

        val runBuilders = LinkedHashMap<RunKey, RunBuilder>()

        for (c in 0 until cols) {
            val attrs = row.getAttrs(c)
            val isInverse = (attrs and CellAttr.INVERSE) != 0
            val isBold = (attrs and CellAttr.BOLD) != 0
            val isDim = (attrs and CellAttr.DIM) != 0
            val isItalic = (attrs and CellAttr.ITALIC) != 0
            val isHidden = (attrs and CellAttr.HIDDEN) != 0
            val isContinuation = (attrs and CellAttr.WIDE_CONTINUATION) != 0

            var fgArgb = resolveColor(row.getFg(c), theme, defaultFgArgb, isBold && !isInverse)
            var bgArgb = resolveColor(row.getBg(c), theme, defaultBgArgb, false)
            if (isInverse) {
                val tmp = fgArgb
                fgArgb = bgArgb
                bgArgb = tmp
            }
            if (isDim) {
                fgArgb = applyDimAlpha(fgArgb)
            }

            // 背景色块合并（与默认背景不同才绘制）
            if (bgArgb != defaultBgArgb) {
                if (bgStart == -1) {
                    bgStart = c
                    bgColor = bgArgb
                } else if (bgColor != bgArgb) {
                    bgSpans += BgSpan(bgStart, c, bgColor)
                    bgStart = c
                    bgColor = bgArgb
                }
            } else if (bgStart != -1) {
                bgSpans += BgSpan(bgStart, c, bgColor)
                bgStart = -1
            }

            // 装饰线
            val hasUnderline = (attrs and CellAttr.UNDERLINE) != 0
            val hasCurly = (attrs and CellAttr.CURLY_UNDERLINE) != 0
            val hasStrike = (attrs and CellAttr.STRIKETHROUGH) != 0
            if ((hasUnderline || hasCurly || hasStrike) && !isHidden) {
                decorations += DecorationSpan(c, c + 1, fgArgb, hasUnderline, hasCurly, hasStrike)
            }

            // 文字字形收集（Box Drawing / Block Elements / Powerline 走矢量手绘；多码点 Grapheme 走 Shaping）
            if (isContinuation || isHidden) continue
            val grapheme = row.getGrapheme(c)
            if (grapheme != null) {
                val resolved = fontManager.resolveGlyph(row.codePoints[c], bold = isBold, italic = isItalic)
                graphemeCells += GraphemeCell(c, grapheme, fgArgb, resolved.font)
                continue
            }
            val cp = row.codePoints[c]
            if (cp == 0x20 || cp == 0) continue

            if (VectorGlyphs.isVectorGlyph(cp)) {
                vectorGlyphs += VectorGlyphCell(c, cp, fgArgb)
                continue
            }

            val resolved = fontManager.resolveGlyph(cp, bold = isBold, italic = isItalic)
            if (resolved.glyphId != 0.toShort()) {
                val key = RunKey(resolved.font, fgArgb)
                val builder = runBuilders.getOrPut(key) { RunBuilder() }
                builder.glyphs.add(resolved.glyphId)
                builder.xpos.add(c * cellWidth)
            }
        }

        if (bgStart != -1) {
            bgSpans += BgSpan(bgStart, cols, bgColor)
        }

        val textRuns = ArrayList<TextRun>(runBuilders.size)
        for ((key, builder) in runBuilders) {
            val glyphArr = ShortArray(builder.glyphs.size) { builder.glyphs[it] }
            val xposArr = FloatArray(builder.xpos.size) { builder.xpos[it] }
            val blob = TextBlob.makeFromPosH(glyphArr, xposArr, fontManager.baselineOffset, key.font)
            if (blob != null) {
                textRuns += TextRun(blob, key.argb)
            }
        }

        return CachedRowVisual(
            rowVersion = row.version,
            cols = cols,
            bgSpans = bgSpans,
            textRuns = textRuns,
            vectorGlyphs = vectorGlyphs,
            graphemeCells = graphemeCells,
            decorations = decorations,
        )
    }

    private fun resolveColor(
        color: TerminalColor,
        theme: TerminalTheme,
        defaultArgb: Int,
        brightenAnsi0To7: Boolean,
    ): Int {
        return when (color.type) {
            TerminalColor.TYPE_DEFAULT -> defaultArgb
            TerminalColor.TYPE_RGB -> (0xFF shl 24) or color.rgb
            TerminalColor.TYPE_INDEXED -> {
                val idx = color.index
                when {
                    idx in 0..7 -> theme.ansi16[if (brightenAnsi0To7) idx + 8 else idx]
                    idx in 8..15 -> theme.ansi16[idx]
                    idx in 16..231 -> xterm256CubeArgb(idx)
                    idx in 232..255 -> {
                        val gray = 8 + (idx - 232) * 10
                        (0xFF shl 24) or (gray shl 16) or (gray shl 8) or gray
                    }
                    else -> defaultArgb
                }
            }
            else -> defaultArgb
        }
    }

    private fun xterm256CubeArgb(idx: Int): Int {
        val v = idx - 16
        val r = cubeComponent(v / 36)
        val g = cubeComponent((v / 6) % 6)
        val b = cubeComponent(v % 6)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun cubeComponent(c: Int): Int = if (c == 0) 0 else 55 + c * 40

    private fun applyDimAlpha(argb: Int): Int {
        val a = ((argb ushr 24) and 0xFF) * 165 / 255
        return (a shl 24) or (argb and 0x00FFFFFF)
    }
}
