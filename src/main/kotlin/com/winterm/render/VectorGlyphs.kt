package com.winterm.render

import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Paint
import org.jetbrains.skia.PaintMode
import org.jetbrains.skia.Path
import org.jetbrains.skia.PathBuilder
import org.jetbrains.skia.Rect
import kotlin.math.max
import kotlin.math.round

/**
 * 终端矢量手绘图形引擎（参考 xterm.js CustomGlyphs 设计）：
 * 拦截以下 Unicode 区间并直接用 Skia 贴合单元格像素边界绘制，彻底消除断线、白缝与粗细不均：
 * - Box Drawing (`U+2500..U+257F`)
 * - Block Elements (`U+2580..U+259F`)
 * - Powerline (`U+E0B0..U+E0B3`)
 */
object VectorGlyphs {

    fun isVectorGlyph(cp: Int): Boolean {
        return (cp in 0x2500..0x259F) || (cp in 0xE0B0..0xE0B3)
    }

    /**
     * 绘制矢量字形；若该码点已被处理返回 true，否则返回 false 交由字体引擎渲染。
     */
    fun draw(
        canvas: Canvas,
        cp: Int,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        argb: Int,
        fillPaint: Paint,
    ): Boolean {
        return when (cp) {
            in 0x2580..0x259F -> drawBlockElement(canvas, cp, x, y, w, h, argb, fillPaint)
            in 0x2500..0x257F -> drawBoxDrawing(canvas, cp, x, y, w, h, argb, fillPaint)
            in 0xE0B0..0xE0B3 -> drawPowerline(canvas, cp, x, y, w, h, argb, fillPaint)
            else -> false
        }
    }

    private fun drawBlockElement(
        canvas: Canvas,
        cp: Int,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        argb: Int,
        paint: Paint,
    ): Boolean {
        paint.mode = PaintMode.FILL
        paint.isAntiAlias = false
        paint.color = argb

        fun rect(rx: Float, ry: Float, rw: Float, rh: Float) {
            canvas.drawRect(Rect.makeXYWH(x + rx, y + ry, rw, rh), paint)
        }

        when (cp) {
            0x2580 -> rect(0f, 0f, w, h * 0.5f)                                  // ▀ Upper half
            in 0x2581..0x2588 -> {                                               // ▁..█ Lower 1/8..8/8
                val frac = (cp - 0x2580) / 8f
                val rh = h * frac
                rect(0f, h - rh, w, rh)
            }
            in 0x2589..0x258F -> {                                               // ▉..▏ Left 7/8..1/8
                val frac = (0x2590 - cp) / 8f
                rect(0f, 0f, w * frac, h)
            }
            0x2590 -> rect(w * 0.5f, 0f, w * 0.5f, h)                            // ▐ Right half
            0x2591 -> {                                                          // ░ Light shade (25%)
                paint.color = multiplyAlpha(argb, 0.25f)
                rect(0f, 0f, w, h)
            }
            0x2592 -> {                                                          // ▒ Medium shade (50%)
                paint.color = multiplyAlpha(argb, 0.50f)
                rect(0f, 0f, w, h)
            }
            0x2593 -> {                                                          // ▓ Dark shade (75%)
                paint.color = multiplyAlpha(argb, 0.75f)
                rect(0f, 0f, w, h)
            }
            0x2594 -> rect(0f, 0f, w, h / 8f)                                    // ▔ Upper 1/8
            0x2595 -> rect(w * 7f / 8f, 0f, w / 8f, h)                           // ▕ Right 1/8
            in 0x2596..0x259F -> {                                               // 四象限组合块
                val mask = QUADRANT_MASKS[cp - 0x2596]
                val hw = w * 0.5f
                val hh = h * 0.5f
                if ((mask and 1) != 0) rect(0f, 0f, hw, hh)     // UL
                if ((mask and 2) != 0) rect(hw, 0f, w - hw, hh) // UR
                if ((mask and 4) != 0) rect(0f, hh, hw, h - hh) // LL
                if ((mask and 8) != 0) rect(hw, hh, w - hw, h - hh) // LR
            }
            else -> return false
        }
        return true
    }

    private fun drawPowerline(
        canvas: Canvas,
        cp: Int,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        argb: Int,
        paint: Paint,
    ): Boolean {
        paint.isAntiAlias = true
        paint.color = argb
        val midY = y + h * 0.5f

        when (cp) {
            0xE0B0 -> { // Right solid triangle
                paint.mode = PaintMode.FILL
                val path = PathBuilder()
                    .moveTo(x, y)
                    .lineTo(x + w, midY)
                    .lineTo(x, y + h)
                    .closePath()
                    .detach()
                path.use { canvas.drawPath(it, paint) }
            }
            0xE0B1 -> { // Right thin chevron
                paint.mode = PaintMode.STROKE
                paint.strokeWidth = max(1f, round(w / 9f))
                val path = PathBuilder()
                    .moveTo(x, y)
                    .lineTo(x + w, midY)
                    .lineTo(x, y + h)
                    .detach()
                path.use { canvas.drawPath(it, paint) }
            }
            0xE0B2 -> { // Left solid triangle
                paint.mode = PaintMode.FILL
                val path = PathBuilder()
                    .moveTo(x + w, y)
                    .lineTo(x, midY)
                    .lineTo(x + w, y + h)
                    .closePath()
                    .detach()
                path.use { canvas.drawPath(it, paint) }
            }
            0xE0B3 -> { // Left thin chevron
                paint.mode = PaintMode.STROKE
                paint.strokeWidth = max(1f, round(w / 9f))
                val path = PathBuilder()
                    .moveTo(x + w, y)
                    .lineTo(x, midY)
                    .lineTo(x + w, y + h)
                    .detach()
                path.use { canvas.drawPath(it, paint) }
            }
            else -> return false
        }
        return true
    }

    private fun drawBoxDrawing(
        canvas: Canvas,
        cp: Int,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        argb: Int,
        paint: Paint,
    ): Boolean {
        val light = max(1f, round(w / 8f))
        val heavy = light * 2f
        val cx = x + w * 0.5f
        val cy = y + h * 0.5f

        // 圆角弧线：╭ ╮ ╯ ╰ (U+256D..U+2570)
        if (cp in 0x256D..0x2570) {
            paint.mode = PaintMode.STROKE
            paint.isAntiAlias = true
            paint.strokeWidth = light
            paint.color = argb
            val pb = PathBuilder()
            when (cp) {
                0x256D -> pb.moveTo(cx, y + h).quadTo(cx, cy, x + w, cy) // ╭
                0x256E -> pb.moveTo(x, cy).quadTo(cx, cy, cx, y + h)     // ╮
                0x256F -> pb.moveTo(x, cy).quadTo(cx, cy, cx, y)         // ╯
                0x2570 -> pb.moveTo(cx, y).quadTo(cx, cy, x + w, cy)     // ╰
            }
            pb.detach().use { canvas.drawPath(it, paint) }
            return true
        }

        // 斜线：╱ ╲ ╳ (U+2571..U+2573)
        if (cp in 0x2571..0x2573) {
            paint.mode = PaintMode.STROKE
            paint.isAntiAlias = true
            paint.strokeWidth = light
            paint.color = argb
            if (cp == 0x2571 || cp == 0x2573) canvas.drawLine(x + w, y, x, y + h, paint)
            if (cp == 0x2572 || cp == 0x2573) canvas.drawLine(x, y, x + w, y + h, paint)
            return true
        }

        // 常见盒线（编码：每位2bit: 0=无, 1=细, 2=粗, 3=双；顺序 Left[0..1], Right[2..3], Up[4..5], Down[6..7]）
        val code = BOX_MAP[cp] ?: return false
        val left = code and 3
        val right = (code ushr 2) and 3
        val up = (code ushr 4) and 3
        val down = (code ushr 6) and 3

        paint.mode = PaintMode.FILL
        paint.isAntiAlias = false
        paint.color = argb

        val dblGap = max(light, 1.5f)

        fun drawH(x1: Float, x2: Float, style: Int) {
            when (style) {
                1 -> canvas.drawRect(Rect.makeLTRB(x1, cy - light * 0.5f, x2, cy + light * 0.5f), paint)
                2 -> canvas.drawRect(Rect.makeLTRB(x1, cy - heavy * 0.5f, x2, cy + heavy * 0.5f), paint)
                3 -> {
                    canvas.drawRect(Rect.makeLTRB(x1, cy - dblGap - light * 0.5f, x2, cy - dblGap + light * 0.5f), paint)
                    canvas.drawRect(Rect.makeLTRB(x1, cy + dblGap - light * 0.5f, x2, cy + dblGap + light * 0.5f), paint)
                }
            }
        }

        fun drawV(y1: Float, y2: Float, style: Int) {
            when (style) {
                1 -> canvas.drawRect(Rect.makeLTRB(cx - light * 0.5f, y1, cx + light * 0.5f, y2), paint)
                2 -> canvas.drawRect(Rect.makeLTRB(cx - heavy * 0.5f, y1, cx + heavy * 0.5f, y2), paint)
                3 -> {
                    canvas.drawRect(Rect.makeLTRB(cx - dblGap - light * 0.5f, y1, cx - dblGap + light * 0.5f, y2), paint)
                    canvas.drawRect(Rect.makeLTRB(cx + dblGap - light * 0.5f, y1, cx + dblGap + light * 0.5f, y2), paint)
                }
            }
        }

        val halfCenterW = if (up == 2 || down == 2) heavy * 0.5f else light * 0.5f
        val halfCenterH = if (left == 2 || right == 2) heavy * 0.5f else light * 0.5f

        if (left > 0) drawH(x, cx + halfCenterW, left)
        if (right > 0) drawH(cx - halfCenterW, x + w, right)
        if (up > 0) drawV(y, cy + halfCenterH, up)
        if (down > 0) drawV(cy - halfCenterH, y + h, down)
        return true
    }

    private fun multiplyAlpha(argb: Int, factor: Float): Int {
        val a = (((argb ushr 24) and 0xFF) * factor).toInt().coerceIn(0, 255)
        return (a shl 24) or (argb and 0x00FFFFFF)
    }

    // 1=UL, 2=UR, 4=LL, 8=LR
    private val QUADRANT_MASKS = intArrayOf(
        4,          // U+2596 ▖
        8,          // U+2597 ▗
        1,          // U+2598 ▘
        1 or 4 or 8,// U+2599 ▙
        1 or 8,     // U+259A ▚
        1 or 2 or 4,// U+259B ▛
        1 or 2 or 8,// U+259C ▜
        2,          // U+259D ▝
        2 or 4,     // U+259E ▞
        2 or 4 or 8,// U+259F ▟
    )

    private fun b(l: Int, r: Int, u: Int, d: Int): Int = l or (r shl 2) or (u shl 4) or (d shl 6)

    // 覆盖最常用单线/粗线/双线 Box Drawing 字符
    private val BOX_MAP: Map<Int, Int> = mapOf(
        0x2500 to b(1, 1, 0, 0), // ─
        0x2501 to b(2, 2, 0, 0), // ━
        0x2502 to b(0, 0, 1, 1), // │
        0x2503 to b(0, 0, 2, 2), // ┃
        0x250C to b(0, 1, 0, 1), // ┌
        0x250D to b(0, 2, 0, 1), // ┍
        0x250E to b(0, 1, 0, 2), // ┎
        0x250F to b(0, 2, 0, 2), // ┏
        0x2510 to b(1, 0, 0, 1), // ┐
        0x2511 to b(2, 0, 0, 1), // ┑
        0x2512 to b(1, 0, 0, 2), // ┒
        0x2513 to b(2, 0, 0, 2), // ┓
        0x2514 to b(0, 1, 1, 0), // └
        0x2515 to b(0, 2, 1, 0), // ┕
        0x2516 to b(0, 1, 2, 0), // ┖
        0x2517 to b(0, 2, 2, 0), // ┗
        0x2518 to b(1, 0, 1, 0), // ┘
        0x2519 to b(2, 0, 1, 0), // ┙
        0x251A to b(1, 0, 2, 0), // ┚
        0x251B to b(2, 0, 2, 0), // ┛
        0x251C to b(0, 1, 1, 1), // ├
        0x251D to b(0, 2, 1, 1), // ┝
        0x2520 to b(0, 1, 2, 2), // ┠
        0x2523 to b(0, 2, 2, 2), // ┣
        0x2524 to b(1, 0, 1, 1), // ┤
        0x2525 to b(2, 0, 1, 1), // ┥
        0x2528 to b(1, 0, 2, 2), // ┨
        0x252B to b(2, 0, 2, 2), // ┫
        0x252C to b(1, 1, 0, 1), // ┬
        0x252F to b(2, 2, 0, 1), // ┯
        0x2530 to b(1, 1, 0, 2), // ┰
        0x2533 to b(2, 2, 0, 2), // ┳
        0x2534 to b(1, 1, 1, 0), // ┴
        0x2537 to b(2, 2, 1, 0), // ┷
        0x2538 to b(1, 1, 2, 0), // ┸
        0x253B to b(2, 2, 2, 0), // ┻
        0x253C to b(1, 1, 1, 1), // ┼
        0x253F to b(2, 2, 1, 1), // ┿
        0x2542 to b(1, 1, 2, 2), // ╂
        0x254B to b(2, 2, 2, 2), // ╋
        0x2550 to b(3, 3, 0, 0), // ═
        0x2551 to b(0, 0, 3, 3), // ║
        0x2554 to b(0, 3, 0, 3), // ╔
        0x2557 to b(3, 0, 0, 3), // ╗
        0x255A to b(0, 3, 3, 0), // ╚
        0x255D to b(3, 0, 3, 0), // ╝
        0x2560 to b(0, 3, 3, 3), // ╠
        0x2563 to b(3, 0, 3, 3), // ╣
        0x2566 to b(3, 3, 0, 3), // ╦
        0x2569 to b(3, 3, 3, 0), // ╩
        0x256C to b(3, 3, 3, 3), // ╬
        0x2574 to b(1, 0, 0, 0), // ╴
        0x2575 to b(0, 0, 1, 0), // ╵
        0x2576 to b(0, 1, 0, 0), // ╶
        0x2577 to b(0, 0, 0, 1), // ╷
        0x2578 to b(2, 0, 0, 0), // ╸
        0x2579 to b(0, 0, 2, 0), // ╹
        0x257A to b(0, 2, 0, 0), // ╺
        0x257B to b(0, 0, 0, 2), // ╻
    )
}
