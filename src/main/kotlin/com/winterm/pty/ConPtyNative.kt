package com.winterm.pty

import com.winterm.nativebridge.NativeLoader
import java.nio.ByteBuffer

/**
 * Windows ConPTY + Job Object 纯 JNI 原生方法声明（实现位于 `native/jni/conpty_jni.c`）。
 */
internal object ConPtyNative {
    init {
        NativeLoader.ensureLoaded()
    }

    @JvmStatic external fun nativeStart(commandLine: String, workingDir: String?, cols: Int, rows: Int): Long
    @JvmStatic external fun nativeReadDirect(handle: Long, directBuf: ByteBuffer, maxLen: Int): Int
    @JvmStatic external fun nativeRead(handle: Long, buffer: ByteArray, maxLen: Int): Int
    @JvmStatic external fun nativeWrite(handle: Long, data: ByteArray, offset: Int, length: Int): Int
    @JvmStatic external fun nativeResize(handle: Long, cols: Int, rows: Int)
    @JvmStatic external fun nativeWaitForExit(handle: Long): Int
    @JvmStatic external fun nativeIsAlive(handle: Long): Boolean
    @JvmStatic external fun nativeClosePseudoConsole(handle: Long)
    @JvmStatic external fun nativeFree(handle: Long)
}
