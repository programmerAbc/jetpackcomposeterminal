package com.winterm.core.ghostty

import com.winterm.nativebridge.NativeLoader
import java.nio.ByteBuffer

/**
 * 官方 libghostty-vt 1.0.2 纯 JNI 原生方法声明（实现位于 `native/jni/ghostty_jni.c`）。
 * 所有热路径均采用 `DirectByteBuffer` 零拷贝、零 `malloc/free` 直传。
 */
internal object GhosttyNative {
    init {
        NativeLoader.ensureLoaded()
    }

    @JvmStatic external fun nativeCreate(callbackTarget: Any, cols: Int, rows: Int): Long
    @JvmStatic external fun nativeDestroy(handle: Long)
    @JvmStatic external fun nativeSetDefaultColors(handle: Long, fgArgb: Int, bgArgb: Int)
    @JvmStatic external fun nativeVtWriteDirect(handle: Long, directBuf: ByteBuffer, offset: Int, length: Int)
    @JvmStatic external fun nativeVtWrite(handle: Long, data: ByteArray, offset: Int, length: Int)
    @JvmStatic external fun nativeResize(handle: Long, cols: Int, rows: Int, cellW: Int, cellH: Int): Boolean
    @JvmStatic external fun nativeQueryDecMode(handle: Long, modeNum: Int): Boolean
    @JvmStatic external fun nativeScrollDelta(handle: Long, deltaLines: Int)
    @JvmStatic external fun nativeScrollToRow(handle: Long, rowOffset: Long)
    @JvmStatic external fun nativeScrollToBottom(handle: Long)
    @JvmStatic external fun nativeGetScrollbar(handle: Long, out3: LongArray)
    @JvmStatic external fun nativeBeginUpdate(handle: Long, outMeta4: LongArray)

    @JvmStatic external fun nativeEndUpdateAndReadDirtyDirect(
        handle: Long,
        cursorMeta6: IntArray,
        expectedCols: Int,
        expectedRows: Int,
        dirtyRowsBuf: ByteBuffer,
        wrappedRowsBuf: ByteBuffer,
        codePointsBuf: ByteBuffer,
        fgBuf: ByteBuffer,
        bgBuf: ByteBuffer,
        attrsBuf: ByteBuffer,
        graphemes: Array<String?>,
    ): Int
}
