package com.winterm.render

import org.jetbrains.skia.Font
import org.jetbrains.skia.FontEdging
import org.jetbrains.skia.FontHinting
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontStyle
import org.jetbrains.skia.Typeface
import java.io.Closeable
import kotlin.math.ceil
import kotlin.math.round

/**
 * 字体管理与物理像素 DPI 对齐度量：
 * - 加载等宽主字体（普通 / 粗体 / 斜体 / 粗斜体）；
 * - 按 `density` 将 `cellWidth`、`cellHeight`、`baseline` 对齐到物理像素边界，消除高分屏 1px 白缝与文字发虚；
 * - 维护码点 → (Font, glyphId) 缓存及系统回退字体链（支持中文与 Emoji）。
 */
class FontManager(
    familyName: String = DEFAULT_FONT_FAMILY,
    val fontSizePx: Float = 15f,
    val density: Float = 1f,
    lineHeightMultiplier: Float = 1.2f,
) : Closeable {

    data class GlyphResolution(
        val font: Font,
        val glyphId: Short,
    )

    private val fontMgr = FontMgr.default
    private val ownedTypefaces = mutableListOf<Typeface>()
    private val ownedFonts = mutableListOf<Font>()

    val regularFont: Font
    val boldFont: Font
    val italicFont: Font
    val boldItalicFont: Font

    /** 逻辑像素单元格宽度（已对齐物理像素网格） */
    val cellWidth: Float

    /** 逻辑像素单元格高度（已对齐物理像素网格） */
    val cellHeight: Float

    /** 行顶到基线的逻辑像素偏移（已对齐物理像素网格） */
    val baselineOffset: Float

    val underlineOffset: Float
    val strikethroughOffset: Float

    private val fallbackFonts = mutableMapOf<Int, MutableList<Font>>() // styleKey -> fallback fonts
    private val glyphCache = HashMap<Long, GlyphResolution>(2048)

    init {
        val resolvedFamily = resolvePrimaryFamily(familyName)
        regularFont = createFont(resolvedFamily, FontStyle.NORMAL)
        boldFont = createFont(resolvedFamily, FontStyle.BOLD)
        italicFont = createFont(resolvedFamily, FontStyle.ITALIC)
        boldItalicFont = createFont(resolvedFamily, FontStyle.BOLD_ITALIC)

        val rawAdvance = regularFont.measureTextWidth("M").coerceAtLeast(6f)
        val metrics = regularFont.metrics
        val rawLineHeight = ((metrics.descent - metrics.ascent + metrics.leading) * lineHeightMultiplier)
            .coerceAtLeast(fontSizePx)

        // 对齐到物理像素网格，避免 125% / 150% DPI 下相邻单元格出现细缝
        cellWidth = snapToPhysicalPixel(rawAdvance, ceilMode = true)
        cellHeight = snapToPhysicalPixel(rawLineHeight, ceilMode = true)

        val extraLeading = (cellHeight - (metrics.descent - metrics.ascent)).coerceAtLeast(0f)
        baselineOffset = snapToPhysicalPixel(-metrics.ascent + extraLeading * 0.5f, ceilMode = false)
        underlineOffset = snapToPhysicalPixel(baselineOffset + (metrics.descent * 0.35f).coerceAtLeast(1.5f), ceilMode = false)
        strikethroughOffset = snapToPhysicalPixel(baselineOffset + metrics.ascent * 0.35f, ceilMode = false)
    }

    private fun snapToPhysicalPixel(logicalPx: Float, ceilMode: Boolean): Float {
        val d = density.coerceAtLeast(1f)
        val phys = logicalPx * d
        val snapped = if (ceilMode) ceil(phys) else round(phys)
        return snapped / d
    }

    private fun resolvePrimaryFamily(preferred: String): String? {
        val candidates = listOf(
            preferred,
            "CaskaydiaMono Nerd Font",
            "CaskaydiaCove Nerd Font",
            "JetBrainsMono Nerd Font",
            "Cascadia Mono",
            "JetBrains Mono",
            "Consolas",
            "Courier New",
        )
        for (name in candidates) {
            val tf = fontMgr.matchFamilyStyle(name, FontStyle.NORMAL)
            if (tf != null) {
                tf.close()
                return name
            }
        }
        return null
    }

    private fun createFont(family: String?, style: FontStyle): Font {
        val tf = fontMgr.matchFamilyStyle(family, style)
            ?: fontMgr.matchFamilyStyle(family, FontStyle.NORMAL)
            ?: fontMgr.matchFamilyStyle(null, style)
        if (tf != null) ownedTypefaces += tf
        return Font(tf, fontSizePx).apply {
            isSubpixel = true
            edging = FontEdging.SUBPIXEL_ANTI_ALIAS
            hinting = FontHinting.SLIGHT
            ownedFonts += this
        }
    }

    fun primaryFont(bold: Boolean, italic: Boolean): Font = when {
        bold && italic -> boldItalicFont
        bold -> boldFont
        italic -> italicFont
        else -> regularFont
    }

    /** 查找码点对应的最佳 Font 与 glyphId（带缓存与系统回退） */
    fun resolveGlyph(codePoint: Int, bold: Boolean, italic: Boolean): GlyphResolution {
        val styleKey = (if (bold) 1 else 0) or (if (italic) 2 else 0)
        val cacheKey = (styleKey.toLong() shl 32) or (codePoint.toLong() and 0xFFFFFFFFL)
        glyphCache[cacheKey]?.let { return it }

        val primary = primaryFont(bold, italic)
        val primaryGlyph = primary.getUTF32Glyph(codePoint)
        if (primaryGlyph != 0.toShort()) {
            val res = GlyphResolution(primary, primaryGlyph)
            putCache(cacheKey, res)
            return res
        }

        // 检查已有回退字体列表
        val list = fallbackFonts.getOrPut(styleKey) { mutableListOf() }
        for (fb in list) {
            val g = fb.getUTF32Glyph(codePoint)
            if (g != 0.toShort()) {
                val res = GlyphResolution(fb, g)
                putCache(cacheKey, res)
                return res
            }
        }

        // 请求系统字体管理器匹配支持该码点的回退字体（如微软雅黑 / Segoe UI Emoji / Nerd Font）
        val fontStyle = when (styleKey) {
            1 -> FontStyle.BOLD
            2 -> FontStyle.ITALIC
            3 -> FontStyle.BOLD_ITALIC
            else -> FontStyle.NORMAL
        }
        val matchedTf = fontMgr.matchFamilyStyleCharacter(null, fontStyle, arrayOf("zh-CN", "en-US"), codePoint)
        if (matchedTf != null) {
            ownedTypefaces += matchedTf
            val fbFont = Font(matchedTf, fontSizePx).apply {
                isSubpixel = true
                edging = FontEdging.SUBPIXEL_ANTI_ALIAS
                hinting = FontHinting.SLIGHT
                ownedFonts += this
            }
            list += fbFont
            val g = fbFont.getUTF32Glyph(codePoint)
            val res = GlyphResolution(fbFont, g)
            putCache(cacheKey, res)
            return res
        }

        val fallback = GlyphResolution(primary, 0.toShort())
        putCache(cacheKey, fallback)
        return fallback
    }

    private fun putCache(key: Long, value: GlyphResolution) {
        if (glyphCache.size >= MAX_GLYPH_CACHE) {
            glyphCache.clear()
        }
        glyphCache[key] = value
    }

    override fun close() {
        glyphCache.clear()
        fallbackFonts.clear()
        for (f in ownedFonts) f.close()
        ownedFonts.clear()
        for (tf in ownedTypefaces) tf.close()
        ownedTypefaces.clear()
    }

    companion object {
        const val DEFAULT_FONT_FAMILY = "Cascadia Mono"
        private const val MAX_GLYPH_CACHE = 16_384

        /** 自动扫描本机已安装的全部等宽字体（含 Maple Mono / Nerd Font / Cascadia / JetBrains / Sarasa / Consolas 等） */
        fun availableMonospaceFonts(): List<String> {
            val mgr = FontMgr.default
            val found = LinkedHashSet<String>()
            val count = mgr.familiesCount
            for (i in 0 until count) {
                val name = mgr.getFamilyName(i).trim()
                if (name.isEmpty() || name.startsWith("@")) continue
                val tf = mgr.matchFamilyStyle(name, FontStyle.NORMAL) ?: continue
                try {
                    val isMono = if (tf.isFixedPitch) {
                        true
                    } else {
                        // 部分带中文的编程等宽字体（如 Maple Mono / Sarasa / Nerd Font）未置位 isFixedPitch，
                        // 通过实测 'i' / 'M' / 'W' 字宽一致来准确识别
                        Font(tf, 16f).use { f ->
                            val wi = f.measureTextWidth("i")
                            val wm = f.measureTextWidth("M")
                            val ww = f.measureTextWidth("W")
                            wi > 2f && kotlin.math.abs(wi - wm) < 0.35f && kotlin.math.abs(wm - ww) < 0.35f
                        }
                    }
                    if (isMono) {
                        found += name
                    }
                } finally {
                    tf.close()
                }
            }
            if (found.isEmpty()) {
                return listOf(DEFAULT_FONT_FAMILY, "Consolas", "Courier New")
            }
            return found.sortedWith(compareBy<String>({ !it.contains("Maple", ignoreCase = true) && !it.contains("Cascadia", ignoreCase = true) && !it.contains("JetBrains", ignoreCase = true) }, { it.lowercase() }))
        }
    }
}
