package com.winterm.pty

import java.io.Closeable

/**
 * PTY 会话抽象接口，隔离 Windows ConPTY 实现与上层终端逻辑，便于单元测试注入假 PTY。
 */
interface PtyConnector : Closeable {
    val isAlive: Boolean

    fun write(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size)

    fun resize(cols: Int, rows: Int)
}
