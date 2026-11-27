package com.winterm.core.vt

import java.nio.charset.StandardCharsets

/**
 * VT500 解析器回调接口（零对象分配设计：CSI 参数通过复用 IntArray 传递）。
 */
interface VtHandler {
    fun print(codePoint: Int)
    fun execute(c0Byte: Int)
    fun escDispatch(intermediates: Int, intermediateCount: Int, finalByte: Int)
    fun csiDispatch(
        privateMarker: Int,
        params: IntArray,
        paramCount: Int,
        intermediates: Int,
        intermediateCount: Int,
        finalByte: Int,
        subparamMask: Int = 0,
    )
    fun oscDispatch(command: Int, payload: String)
}

/**
 * 基于 Paul Williams VT500 状态机规范的零正则字节流解析器。
 * - 无任何正则匹配，热路径（ASCII 打印、CSI 参数解析）零堆对象分配；
 * - 完整支持跨分片 UTF-8、ESC/CSI/OSC/DCS/APC 状态转换；
 * - 支持冒号子参数兼容（如 SGR 38:2::r:g:b 或 4:3）。
 */
class VtParser(private val handler: VtHandler) {
    private enum class State {
        GROUND,
        ESCAPE,
        ESCAPE_INTERMEDIATE,
        CSI_ENTRY,
        CSI_PARAM,
        CSI_INTERMEDIATE,
        CSI_IGNORE,
        OSC_STRING,
        OSC_ESCAPE, // OSC 中收到 ESC，等待 '\' (ST)
        DCS_ENTRY,
        DCS_PASSTHROUGH,
        DCS_ESCAPE,
        SOS_PM_APC_STRING,
        SOS_PM_APC_ESCAPE,
    }

    private var state: State = State.GROUND
    private val utf8 = Utf8Decoder()

    // 复用参数数组（避免每次 CSI 分配数组/List）
    private val params = IntArray(MAX_PARAMS)
    private var paramCount: Int = 0
    private var currentParam: Int = 0
    private var hasParamDigit: Boolean = false
    private var nextIsSubparam: Boolean = false
    private var subparamMask: Int = 0 // 第 i 位为 1 表示 params[i] 由冒号 ':' 引导
    private var privateMarker: Int = 0 // '?' '>' '=' '<' 等

    // 中间字节打包（最多存 2 个中间字节，低 8 位为第 1 个）
    private var intermediates: Int = 0
    private var intermediateCount: Int = 0

    // OSC 缓冲（复用 ByteArray）
    private var oscBuf = ByteArray(256)
    private var oscLen: Int = 0

    fun reset() {
        state = State.GROUND
        utf8.reset()
        clearParams()
        oscLen = 0
    }

    fun feed(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset) {
        val end = (offset + length).coerceAtMost(bytes.size)
        var i = offset
        while (i < end) {
            val b = bytes[i].toInt() and 0xFF
            i++

            // 快速路径：GROUND 状态下的可打印 ASCII 直接输出
            if (state == State.GROUND && !utf8.isInSequence && b in 0x20..0x7E) {
                handler.print(b)
                continue
            }

            processByte(b)
        }
    }

    private fun processByte(b: Int) {
        // 全局 Anywhere 转换：CAN (0x18) / SUB (0x1A) 立即中止当前控制序列回到 GROUND
        if (b == 0x18 || b == 0x1A) {
            utf8.reset()
            state = State.GROUND
            handler.execute(b)
            return
        }

        // 在非字符串状态下收到 ESC (0x1B) 立即转入 ESCAPE
        if (b == 0x1B && state != State.OSC_STRING && state != State.DCS_PASSTHROUGH && state != State.SOS_PM_APC_STRING) {
            utf8.reset()
            enterEscape()
            return
        }

        when (state) {
            State.GROUND -> handleGround(b)
            State.ESCAPE -> handleEscape(b)
            State.ESCAPE_INTERMEDIATE -> handleEscapeIntermediate(b)
            State.CSI_ENTRY -> handleCsiEntry(b)
            State.CSI_PARAM -> handleCsiParam(b)
            State.CSI_INTERMEDIATE -> handleCsiIntermediate(b)
            State.CSI_IGNORE -> handleCsiIgnore(b)
            State.OSC_STRING -> handleOscString(b)
            State.OSC_ESCAPE -> handleOscEscape(b)
            State.DCS_ENTRY, State.DCS_PASSTHROUGH -> handleDcsString(b)
            State.DCS_ESCAPE -> handleDcsEscape(b)
            State.SOS_PM_APC_STRING -> handleSosString(b)
            State.SOS_PM_APC_ESCAPE -> handleSosEscape(b)
        }
    }

    private fun handleGround(b: Int) {
        if (b < 0x20) {
            if (utf8.isInSequence) {
                utf8.reset()
                handler.print(Utf8Decoder.REPLACEMENT_CHAR)
            }
            handler.execute(b)
        } else if (b == 0x7F) {
            // DEL 在 GROUND 下忽略
        } else if (b < 0x80 && !utf8.isInSequence) {
            handler.print(b)
        } else {
            utf8.feed(b) { cp -> handler.print(cp) }
        }
    }

    private fun enterEscape() {
        intermediates = 0
        intermediateCount = 0
        state = State.ESCAPE
    }

    private fun handleEscape(b: Int) {
        when {
            b < 0x20 -> handler.execute(b)
            b in 0x20..0x2F -> {
                collectIntermediate(b)
                state = State.ESCAPE_INTERMEDIATE
            }
            b == '['.code -> { // CSI
                clearParams()
                state = State.CSI_ENTRY
            }
            b == ']'.code -> { // OSC
                oscLen = 0
                state = State.OSC_STRING
            }
            b == 'P'.code -> { // DCS
                state = State.DCS_ENTRY
            }
            b == 'X'.code || b == '^'.code || b == '_'.code -> { // SOS / PM / APC
                state = State.SOS_PM_APC_STRING
            }
            b in 0x30..0x7E -> {
                handler.escDispatch(intermediates, intermediateCount, b)
                state = State.GROUND
            }
            b == 0x7F -> { /* ignore */ }
            else -> state = State.GROUND
        }
    }

    private fun handleEscapeIntermediate(b: Int) {
        when {
            b < 0x20 -> handler.execute(b)
            b in 0x20..0x2F -> collectIntermediate(b)
            b in 0x30..0x7E -> {
                handler.escDispatch(intermediates, intermediateCount, b)
                state = State.GROUND
            }
            b == 0x7F -> { /* ignore */ }
            else -> state = State.GROUND
        }
    }

    private fun handleCsiEntry(b: Int) {
        when {
            b < 0x20 -> handler.execute(b)
            b in 0x20..0x2F -> {
                collectIntermediate(b)
                state = State.CSI_INTERMEDIATE
            }
            b in 0x30..0x39 -> { // '0'..'9'
                currentParam = b - 0x30
                hasParamDigit = true
                state = State.CSI_PARAM
            }
            b == ';'.code || b == ':'.code -> {
                pushParam(0)
                nextIsSubparam = (b == ':'.code)
                state = State.CSI_PARAM
            }
            b in 0x3C..0x3F -> { // '<' '=' '>' '?'
                privateMarker = b
                state = State.CSI_PARAM
            }
            b in 0x40..0x7E -> {
                dispatchCsi(b)
                state = State.GROUND
            }
            b == 0x7F -> { /* ignore */ }
            else -> state = State.CSI_IGNORE
        }
    }

    private fun handleCsiParam(b: Int) {
        when {
            b < 0x20 -> handler.execute(b)
            b in 0x30..0x39 -> {
                currentParam = (currentParam * 10 + (b - 0x30)).coerceAtMost(65535)
                hasParamDigit = true
            }
            b == ';'.code || b == ':'.code -> {
                pushParam(if (hasParamDigit) currentParam else 0)
                currentParam = 0
                hasParamDigit = false
                nextIsSubparam = (b == ':'.code)
            }
            b in 0x20..0x2F -> {
                finalizeCurrentParam()
                collectIntermediate(b)
                state = State.CSI_INTERMEDIATE
            }
            b in 0x3C..0x3F -> {
                state = State.CSI_IGNORE
            }
            b in 0x40..0x7E -> {
                finalizeCurrentParam()
                dispatchCsi(b)
                state = State.GROUND
            }
            b == 0x7F -> { /* ignore */ }
            else -> state = State.CSI_IGNORE
        }
    }

    private fun handleCsiIntermediate(b: Int) {
        when {
            b < 0x20 -> handler.execute(b)
            b in 0x20..0x2F -> collectIntermediate(b)
            b in 0x30..0x3F -> state = State.CSI_IGNORE
            b in 0x40..0x7E -> {
                dispatchCsi(b)
                state = State.GROUND
            }
            b == 0x7F -> { /* ignore */ }
            else -> state = State.CSI_IGNORE
        }
    }

    private fun handleCsiIgnore(b: Int) {
        when {
            b < 0x20 -> handler.execute(b)
            b in 0x40..0x7E -> state = State.GROUND
        }
    }

    private fun handleOscString(b: Int) {
        when (b) {
            0x07 -> { // BEL 结束 OSC
                dispatchOsc()
                state = State.GROUND
            }
            0x1B -> {
                state = State.OSC_ESCAPE
            }
            else -> {
                if (oscLen < MAX_OSC_LENGTH) {
                    if (oscLen == oscBuf.size) {
                        oscBuf = oscBuf.copyOf((oscBuf.size * 2).coerceAtMost(MAX_OSC_LENGTH))
                    }
                    oscBuf[oscLen++] = b.toByte()
                }
            }
        }
    }

    private fun handleOscEscape(b: Int) {
        if (b == '\\'.code) { // ST (ESC \)
            dispatchOsc()
            state = State.GROUND
        } else {
            // 非 ST，把刚才的 ESC 视作新逃逸序列开始
            enterEscape()
            processByte(b)
        }
    }

    private fun handleDcsString(b: Int) {
        if (b == 0x1B) {
            state = State.DCS_ESCAPE
        } else {
            state = State.DCS_PASSTHROUGH
        }
    }

    private fun handleDcsEscape(b: Int) {
        if (b == '\\'.code) {
            state = State.GROUND
        } else {
            enterEscape()
            processByte(b)
        }
    }

    private fun handleSosString(b: Int) {
        if (b == 0x1B) {
            state = State.SOS_PM_APC_ESCAPE
        }
    }

    private fun handleSosEscape(b: Int) {
        if (b == '\\'.code) {
            state = State.GROUND
        } else {
            enterEscape()
            processByte(b)
        }
    }

    private fun clearParams() {
        paramCount = 0
        currentParam = 0
        hasParamDigit = false
        nextIsSubparam = false
        subparamMask = 0
        privateMarker = 0
        intermediates = 0
        intermediateCount = 0
    }

    private fun pushParam(value: Int) {
        if (paramCount < MAX_PARAMS) {
            if (nextIsSubparam) {
                subparamMask = subparamMask or (1 shl paramCount)
            }
            params[paramCount++] = value
        }
        nextIsSubparam = false
    }

    private fun finalizeCurrentParam() {
        if (hasParamDigit || paramCount > 0) {
            pushParam(if (hasParamDigit) currentParam else 0)
        }
    }

    private fun collectIntermediate(b: Int) {
        if (intermediateCount < 2) {
            intermediates = intermediates or ((b and 0xFF) shl (intermediateCount * 8))
            intermediateCount++
        }
    }

    private fun dispatchCsi(finalByte: Int) {
        handler.csiDispatch(privateMarker, params, paramCount, intermediates, intermediateCount, finalByte, subparamMask)
    }

    private fun dispatchOsc() {
        var sep = -1
        for (i in 0 until oscLen) {
            if (oscBuf[i] == ';'.code.toByte()) {
                sep = i
                break
            }
        }
        val cmd: Int
        val payload: String
        if (sep == -1) {
            cmd = parseDecimal(oscBuf, 0, oscLen)
            payload = ""
        } else {
            cmd = parseDecimal(oscBuf, 0, sep)
            payload = String(oscBuf, sep + 1, oscLen - sep - 1, StandardCharsets.UTF_8)
        }
        oscLen = 0
        if (cmd >= 0) {
            handler.oscDispatch(cmd, payload)
        }
    }

    private fun parseDecimal(buf: ByteArray, from: Int, to: Int): Int {
        if (from >= to) return -1
        var v = 0
        for (i in from until to) {
            val d = (buf[i].toInt() and 0xFF) - '0'.code
            if (d !in 0..9) return -1
            v = v * 10 + d
        }
        return v
    }

    companion object {
        const val MAX_PARAMS = 16
        const val MAX_OSC_LENGTH = 8192
    }
}
