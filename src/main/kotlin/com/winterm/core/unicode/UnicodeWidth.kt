package com.winterm.core.unicode

/**
 * East Asian Width / 终端单元格显示宽度计算（wcwidth 语义）：
 * - 返回 0：控制字符、组合附加符号（Combining Marks）、零宽连接符/变体选择符
 * - 返回 2：CJK 表意文字、全角标点/字母、常见 Emoji 区块
 * - 返回 1：ASCII 及常规半角字符
 */
object UnicodeWidth {

    fun charWidth(codePoint: Int): Int {
        // ASCII 快速路径（覆盖绝大多数终端输出）
        if (codePoint in 0x20..0x7E) return 1
        if (codePoint == 0) return 0
        if (codePoint < 0x20 || (codePoint in 0x7F..0x9F)) return 0

        // 零宽组合字符、变体选择符、ZWJ
        if (isZeroWidth(codePoint)) return 0

        // 宽字符（CJK / 全角 / Emoji）
        if (isWide(codePoint)) return 2

        return 1
    }

    fun isZeroWidth(cp: Int): Boolean {
        if (cp == 0x200B || cp == 0x200C || cp == 0x200D || cp == 0xFEFF) return true
        if (cp in 0xFE00..0xFE0F) return true // Variation Selectors
        if (cp in 0xE0100..0xE01EF) return true // Variation Selectors Supplement
        if (cp in 0x0300..0x036F) return true // Combining Diacritical Marks
        if (cp in 0x1AB0..0x1AFF) return true
        if (cp in 0x1DC0..0x1DFF) return true
        if (cp in 0x20D0..0x20FF) return true
        if (cp in 0xFE20..0xFE2F) return true
        val type = Character.getType(cp)
        return type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt() ||
            type == Character.FORMAT.toInt()
    }

    fun isWide(cp: Int): Boolean {
        return cp >= 0x1100 && (
            cp <= 0x115F || // Hangul Jamo init. consonants
                cp == 0x2329 || cp == 0x232A ||
                (cp in 0x231A..0x231B) || // Watch / Hourglass
                (cp in 0x23E9..0x23F3) ||
                (cp in 0x23F8..0x23FA) ||
                (cp in 0x25FD..0x25FE) ||
                (cp in 0x2614..0x2615) ||
                (cp in 0x2648..0x2653) ||
                cp == 0x267F || cp == 0x2693 || cp == 0x26A1 ||
                (cp in 0x26AA..0x26AB) ||
                (cp in 0x26BD..0x26BE) ||
                (cp in 0x26C4..0x26C5) ||
                cp == 0x26CE || cp == 0x26D4 || cp == 0x26EA ||
                (cp in 0x26F2..0x26F3) || cp == 0x26F5 || cp == 0x26FA || cp == 0x26FD ||
                cp == 0x2705 || (cp in 0x270A..0x270B) || cp == 0x2728 ||
                cp == 0x274C || cp == 0x274E || (cp in 0x2753..0x2755) ||
                cp == 0x2757 || (cp in 0x2795..0x2797) || cp == 0x27B0 || cp == 0x27BF ||
                (cp in 0x2B1B..0x2B1C) || cp == 0x2B50 || cp == 0x2B55 ||
                (cp in 0x2E80..0x303E) || // CJK Radicals .. CJK Symbols
                (cp in 0x3040..0x3247) || // Hiragana, Katakana, Bopomofo, Enclosed CJK
                (cp in 0x3250..0x4DBF) || // CJK Compatibility .. CJK Ext A
                (cp in 0x4E00..0xA4CF) || // CJK Unified Ideographs .. Yi
                (cp in 0xA960..0xA97F) || // Hangul Jamo Extended-A
                (cp in 0xAC00..0xD7A3) || // Hangul Syllables
                (cp in 0xF900..0xFAFF) || // CJK Compatibility Ideographs
                (cp in 0xFE10..0xFE19) || // Vertical forms
                (cp in 0xFE30..0xFE6F) || // CJK Compatibility Forms
                (cp in 0xFF00..0xFF60) || // Fullwidth Forms
                (cp in 0xFFE0..0xFFE6) || // Fullwidth Symbol Variants
                (cp in 0x1F004..0x1FAFF) || // Emoji & Pictographs
                (cp in 0x20000..0x2FFFD) || // CJK Ext B..F
                (cp in 0x30000..0x3FFFD) // CJK Ext G+
            )
    }
}
