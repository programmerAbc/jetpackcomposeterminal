package com.winterm.core.vt

/**
 * 零分配增量 UTF-8 解码器，支持任意字节分片（如管道读取把一个 3 字节中文拆到两次 read 中）。
 * 遇到非法字节序列时输出 Unicode 替换字符 U+FFFD 并恢复同步。
 */
class Utf8Decoder {
    @PublishedApi internal var codePoint: Int = 0
    @PublishedApi internal var remaining: Int = 0
    @PublishedApi internal var minCodePoint: Int = 0

    val isInSequence: Boolean get() = remaining > 0

    fun reset() {
        codePoint = 0
        remaining = 0
        minCodePoint = 0
    }

    /**
     * 喂入单个无符号字节 (0..255)。
     * @return 解码完成时返回 Unicode 码点 (>= 0)；还需要后续字节时返回 [NEED_MORE]；
     *         若当前字节不是合法延续字节导致前序序列中止且当前字节本身是新序列起始，调用方需通过 [decode] 回调处理。
     */
    inline fun feed(byteValue: Int, onCodePoint: (Int) -> Unit) {
        val b = byteValue and 0xFF
        if (remaining == 0) {
            if (b < 0x80) {
                onCodePoint(b)
                return
            }
            startSequence(b, onCodePoint)
            return
        }

        // 期待延续字节 10xxxxxx
        if ((b and 0xC0) == 0x80) {
            codePoint = (codePoint shl 6) or (b and 0x3F)
            remaining--
            if (remaining == 0) {
                val cp = codePoint
                val min = minCodePoint
                codePoint = 0
                minCodePoint = 0
                if (cp < min || cp > 0x10FFFF || (cp in 0xD800..0xDFFF)) {
                    onCodePoint(REPLACEMENT_CHAR)
                } else {
                    onCodePoint(cp)
                }
            }
        } else {
            // 非法中断：先吐出一个 U+FFFD，再把当前字节当作新字节处理
            reset()
            onCodePoint(REPLACEMENT_CHAR)
            if (b < 0x80) {
                onCodePoint(b)
            } else {
                startSequence(b, onCodePoint)
            }
        }
    }

    @PublishedApi
    internal inline fun startSequence(b: Int, onCodePoint: (Int) -> Unit) {
        when {
            (b and 0xE0) == 0xC0 -> {
                codePoint = b and 0x1F
                remaining = 1
                minCodePoint = 0x80
            }
            (b and 0xF0) == 0xE0 -> {
                codePoint = b and 0x0F
                remaining = 2
                minCodePoint = 0x800
            }
            (b and 0xF8) == 0xF0 -> {
                codePoint = b and 0x07
                remaining = 3
                minCodePoint = 0x10000
            }
            else -> {
                onCodePoint(REPLACEMENT_CHAR)
            }
        }
    }

    companion object {
        const val REPLACEMENT_CHAR: Int = 0xFFFD
    }
}
