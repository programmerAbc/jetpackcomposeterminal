package com.winterm.render

import com.winterm.core.buffer.SearchMatch
import com.winterm.core.buffer.ViewportSnapshot
import com.winterm.core.model.CursorShape
import com.winterm.input.SelectionRange
import com.winterm.ui.TerminalTheme
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Paint
import org.jetbrains.skia.PaintMode
import org.jetbrains.skia.PathBuilder
import org.jetbrains.skia.PathEffect
import org.jetbrains.skia.Rect
import org.jetbrains.skia.TextLine
import java.io.Closeable

/**
 * Skia 原生高性能终端渲染器：
 * - 复用 Paint 对象，单帧绘制零额外 Skia 句柄分配；
 * - 逐行命中 [RowRenderCache] 绘制合并背景块、TextBlob 文本、下划线/删除线；
 * - 叠加鼠标选区高亮与光标（Block / Underline / Bar）。
 */
class TerminalRenderer(
    private var fontManager: FontManager,
    private var theme: TerminalTheme,
) : Closeable {

    private val rowCache = RowRenderCache(maxEntries = 256)
    private val bgPaint = Paint().apply { isAntiAlias = false }
    private val vectorPaint = Paint()
    private val textPaint = Paint().apply { isAntiAlias = true }
    private val linePaint = Paint().apply {
        isAntiAlias = false
        strokeWidth = 1f
    }
    private val selectionPaint = Paint().apply {
        isAntiAlias = false
        color = theme.selectionBackgroundArgb
    }
    private val cursorPaint = Paint().apply {
        isAntiAlias = false
        color = theme.cursorArgb
    }
    private val preeditBgPaint = Paint().apply {
        isAntiAlias = false
        color = theme.backgroundArgb
    }
    private val preeditUnderlinePaint = Paint().apply {
        isAntiAlias = false
        strokeWidth = 1.5f
        color = theme.foregroundArgb
        pathEffect = PathEffect.makeDash(floatArrayOf(3f, 2f), 0f)
    }
    private val searchMatchPaint = Paint().apply {
        isAntiAlias = false
        color = theme.searchMatchArgb
    }
    private val searchCurrentPaint = Paint().apply {
        isAntiAlias = false
        color = theme.searchCurrentArgb
    }

    fun updateFontManager(newFontManager: FontManager) {
        if (fontManager !== newFontManager) {
            rowCache.clear()
            fontManager = newFontManager
        }
    }

    fun updateTheme(newTheme: TerminalTheme) {
        if (theme != newTheme) {
            rowCache.clear()
            theme = newTheme
            selectionPaint.color = theme.selectionBackgroundArgb
            cursorPaint.color = theme.cursorArgb
            preeditBgPaint.color = theme.backgroundArgb
            preeditUnderlinePaint.color = theme.foregroundArgb
            searchMatchPaint.color = theme.searchMatchArgb
            searchCurrentPaint.color = theme.searchCurrentArgb
        }
    }

    fun render(
        canvas: Canvas,
        width: Float,
        height: Float,
        snapshot: ViewportSnapshot,
        selection: SelectionRange?,
        paddingLeft: Float = 8f,
        paddingTop: Float = 6f,
        cursorVisibleBlink: Boolean = true,
        preeditText: String = "",
        searchMatches: List<SearchMatch> = emptyList(),
        currentMatchIndex: Int = -1,
    ) {
        val cw = fontManager.cellWidth
        val ch = fontManager.cellHeight

        // 1. 严格裁剪到当前终端区域并用 drawRect 填充背景（严禁 canvas.clear，否则会擦掉顶部标签栏！）
        val bounds = Rect.makeWH(width, height)
        canvas.clipRect(bounds)
        bgPaint.color = theme.backgroundArgb
        canvas.drawRect(bounds, bgPaint)

        val normSelection = selection?.normalized()

        // 2. 逐行渲染（背景 → 选区 → TextBlob → 装饰线）
        for (r in 0 until snapshot.rows) {
            val rowSnap = snapshot.lines[r]
            val absRow = snapshot.topAbsRow + r
            val y = paddingTop + r * ch
            val visual = rowCache.getOrBuild(absRow, rowSnap, fontManager, theme)

            // 合并背景色块
            for (span in visual.bgSpans) {
                bgPaint.color = span.argb
                canvas.drawRect(
                    Rect.makeXYWH(
                        paddingLeft + span.startCol * cw,
                        y,
                        (span.endColExclusive - span.startCol) * cw,
                        ch,
                    ),
                    bgPaint,
                )
            }

            // 选区高亮
            if (normSelection != null && absRow in normSelection.startAbsRow..normSelection.endAbsRow) {
                val selStartCol = if (absRow == normSelection.startAbsRow) normSelection.startCol else 0
                val selEndCol = if (absRow == normSelection.endAbsRow) normSelection.endCol else (snapshot.cols - 1)
                if (selEndCol >= selStartCol) {
                    canvas.drawRect(
                        Rect.makeXYWH(
                            paddingLeft + selStartCol * cw,
                            y,
                            (selEndCol - selStartCol + 1) * cw,
                            ch,
                        ),
                        selectionPaint,
                    )
                }
            }

            // 搜索命中高亮
            if (searchMatches.isNotEmpty()) {
                for (i in searchMatches.indices) {
                    val m = searchMatches[i]
                    if (m.absRow == absRow) {
                        val paint = if (i == currentMatchIndex) searchCurrentPaint else searchMatchPaint
                        canvas.drawRect(
                            Rect.makeXYWH(
                                paddingLeft + m.startCol * cw,
                                y,
                                (m.endColExclusive - m.startCol) * cw,
                                ch,
                            ),
                            paint,
                        )
                    }
                }
            }

            // TextBlob 批量文本绘制
            for (run in visual.textRuns) {
                textPaint.color = run.argb
                canvas.drawTextBlob(run.blob, paddingLeft, y, textPaint)
            }

            // Box Drawing / Block Elements / Powerline 矢量手绘（严丝合缝贴合像素边界）
            for (vg in visual.vectorGlyphs) {
                val drawn = VectorGlyphs.draw(
                    canvas = canvas,
                    cp = vg.codePoint,
                    x = paddingLeft + vg.col * cw,
                    y = y,
                    w = cw,
                    h = ch,
                    argb = vg.argb,
                    fillPaint = vectorPaint,
                )
                if (!drawn) {
                    val resolved = fontManager.resolveGlyph(vg.codePoint, bold = false, italic = false)
                    if (resolved.glyphId != 0.toShort()) {
                        org.jetbrains.skia.TextBlob.makeFromPosH(
                            shortArrayOf(resolved.glyphId),
                            floatArrayOf(paddingLeft + vg.col * cw),
                            y + fontManager.baselineOffset,
                            resolved.font,
                        )?.use { blob ->
                            textPaint.color = vg.argb
                            canvas.drawTextBlob(blob, 0f, 0f, textPaint)
                        }
                    }
                }
            }

            // 多码点 Grapheme / 组合 Emoji（通过 Skia TextLine 完整 Shaping 渲染）
            for (gc in visual.graphemeCells) {
                textPaint.color = gc.argb
                TextLine.make(gc.text, gc.font).use { line ->
                    canvas.drawTextLine(line, paddingLeft + gc.col * cw, y + fontManager.baselineOffset, textPaint)
                }
            }

            // 下划线 / 波浪下划线 / 删除线
            for (dec in visual.decorations) {
                linePaint.color = dec.argb
                val x1 = paddingLeft + dec.startCol * cw
                val x2 = paddingLeft + dec.endColExclusive * cw
                if (dec.curlyUnderline) {
                    val uy = y + fontManager.underlineOffset
                    val amp = 1.5f
                    val step = (cw * 0.25f).coerceAtLeast(2f)
                    val pb = PathBuilder().moveTo(x1, uy)
                    var cxPos = x1
                    var up = true
                    while (cxPos < x2) {
                        val nextX = (cxPos + step).coerceAtMost(x2)
                        val midX = (cxPos + nextX) * 0.5f
                        pb.quadTo(midX, if (up) uy - amp else uy + amp, nextX, uy)
                        cxPos = nextX
                        up = !up
                    }
                    linePaint.mode = PaintMode.STROKE
                    linePaint.isAntiAlias = true
                    pb.detach().use { path -> canvas.drawPath(path, linePaint) }
                    linePaint.isAntiAlias = false
                } else if (dec.underline) {
                    val uy = y + fontManager.underlineOffset
                    canvas.drawLine(x1, uy, x2, uy, linePaint)
                }
                if (dec.strikethrough) {
                    val sy = y + fontManager.strikethroughOffset
                    canvas.drawLine(x1, sy, x2, sy, linePaint)
                }
            }
        }

        // 3. 绘制光标与中文 IME 内联预编辑文本（仅当视口在底部时）
        if (snapshot.scrollOffset == 0) {
            val cx = paddingLeft + snapshot.cursor.col * cw
            val cy = paddingTop + snapshot.cursor.row * ch

            if (preeditText.isNotEmpty()) {
                TextLine.make(preeditText, fontManager.regularFont).use { line ->
                    val preeditW = line.width.coerceAtLeast(cw)
                    canvas.drawRect(Rect.makeXYWH(cx, cy, preeditW + 2f, ch), preeditBgPaint)
                    textPaint.color = theme.foregroundArgb
                    canvas.drawTextLine(line, cx, cy + fontManager.baselineOffset, textPaint)
                    val uy = cy + fontManager.underlineOffset
                    canvas.drawLine(cx, uy, cx + preeditW, uy, preeditUnderlinePaint)
                    // 预编辑尾部绘制细竖线指示输入位置
                    cursorPaint.color = theme.cursorArgb
                    canvas.drawRect(Rect.makeXYWH(cx + preeditW, cy + 1f, 2f, ch - 2f), cursorPaint)
                }
            } else if (snapshot.cursor.visible && cursorVisibleBlink) {
                when (snapshot.cursor.shape) {
                    CursorShape.BLOCK -> {
                        cursorPaint.color = (0xAA shl 24) or (theme.cursorArgb and 0x00FFFFFF)
                        canvas.drawRect(Rect.makeXYWH(cx, cy, cw, ch), cursorPaint)
                    }
                    CursorShape.UNDERLINE -> {
                        cursorPaint.color = theme.cursorArgb
                        canvas.drawRect(Rect.makeXYWH(cx, cy + ch - 2f, cw, 2f), cursorPaint)
                    }
                    CursorShape.BAR -> {
                        cursorPaint.color = theme.cursorArgb
                        canvas.drawRect(Rect.makeXYWH(cx, cy, 2f, ch), cursorPaint)
                    }
                }
            }
        }
    }

    override fun close() {
        rowCache.close()
        bgPaint.close()
        vectorPaint.close()
        textPaint.close()
        linePaint.close()
        selectionPaint.close()
        cursorPaint.close()
        preeditBgPaint.close()
        preeditUnderlinePaint.close()
        searchMatchPaint.close()
        searchCurrentPaint.close()
    }
}
