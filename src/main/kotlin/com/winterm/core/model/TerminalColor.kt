package com.winterm.core.model

/**
 * 紧凑 32-bit 终端颜色编码（零堆分配 value class）：
 * - type 0: 默认前景/背景色
 * - type 1: ANSI 16/256 索引色（低 8 位为索引 0..255）
 * - type 2: 24-bit 真彩色 RGB（低 24 位为 0xRRGGBB）
 */
@JvmInline
value class TerminalColor(val packed: Int) {
    val type: Int get() = (packed ushr 24) and 0xFF
    val index: Int get() = packed and 0xFF
    val rgb: Int get() = packed and 0xFFFFFF

    val isDefault: Boolean get() = type == TYPE_DEFAULT

    companion object {
        const val TYPE_DEFAULT = 0
        const val TYPE_INDEXED = 1
        const val TYPE_RGB = 2

        val DEFAULT = TerminalColor(0)

        fun indexed(index: Int): TerminalColor =
            TerminalColor((TYPE_INDEXED shl 24) or (index and 0xFF))

        fun rgb(r: Int, g: Int, b: Int): TerminalColor =
            TerminalColor(
                (TYPE_RGB shl 24) or
                    ((r and 0xFF) shl 16) or
                    ((g and 0xFF) shl 8) or
                    (b and 0xFF)
            )
    }
}
