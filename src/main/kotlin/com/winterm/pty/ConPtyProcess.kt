package com.winterm.pty

import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Windows 11 ConPTY 会话封装（纯 JNI 实现，零 JNA 依赖）：
 * - 底层 `conpty_jni.c` 创建管道、伪控制台（HPCON）与 Job Object（`JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE`）；
 * - 支持 `onDirectOutput` 零拷贝直通 `DirectByteBuffer` 给 `GhosttyTerminalEngine.feedDirect()`；
 * - 严格按防死锁顺序关闭（关输入管道 + ClosePseudoConsole → 等读线程排空 EOF → 释放所有句柄与 Job Object）。
 */
class ConPtyProcess(
    private val commandLine: String = defaultShellCommand(),
    private val workingDirectory: String? = null,
    initialCols: Int = 120,
    initialRows: Int = 30,
    private val onOutput: (ByteArray, Int) -> Unit = { _, _ -> },
    private val onDirectOutput: ((ByteBuffer, Int) -> Unit)? = null,
    private val onExit: (Int) -> Unit = {},
) : PtyConnector {

    @Volatile
    private var handle: Long = 0L

    private var readerThread: Thread? = null
    private var exitCode: Int = -1

    private val closed = AtomicBoolean(false)
    private val writeLock = Any()
    private val shutdownHook = Thread({ close() }, "winterm-conpty-shutdown")

    override val isAlive: Boolean
        get() {
            val h = handle
            return !closed.get() && h != 0L && ConPtyNative.nativeIsAlive(h)
        }

    init {
        val h = ConPtyNative.nativeStart(commandLine, workingDirectory, initialCols, initialRows)
        check(h != 0L) { "Failed to start ConPTY for '$commandLine'" }
        handle = h
        Runtime.getRuntime().addShutdownHook(shutdownHook)
        startReaderThread(h)
        startWaiterThread(h)
    }

    private fun startReaderThread(h: Long) {
        readerThread = thread(isDaemon = true, name = "winterm-conpty-reader") {
            val directHandler = onDirectOutput
            try {
                if (directHandler != null) {
                    val directBuf = ByteBuffer.allocateDirect(128 * 1024)
                    while (true) {
                        val n = ConPtyNative.nativeReadDirect(h, directBuf, 128 * 1024)
                        if (n <= 0) break
                        directHandler(directBuf, n)
                    }
                } else {
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = ConPtyNative.nativeRead(h, buf, buf.size)
                        if (n <= 0) break
                        onOutput(buf, n)
                    }
                }
            } finally {
                onExit(exitCode)
            }
        }
    }

    private fun startWaiterThread(h: Long) {
        thread(isDaemon = true, name = "winterm-conpty-waiter") {
            exitCode = ConPtyNative.nativeWaitForExit(h)
            if (!closed.get()) {
                close()
            }
        }
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        if (closed.get() || length <= 0) return
        val h = handle
        if (h == 0L) return
        synchronized(writeLock) {
            if (closed.get() || handle == 0L) return
            ConPtyNative.nativeWrite(h, bytes, offset, length)
        }
    }

    override fun resize(cols: Int, rows: Int) {
        if (closed.get()) return
        val h = handle
        if (h != 0L) {
            ConPtyNative.nativeResize(h, cols, rows)
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            Runtime.getRuntime().removeShutdownHook(shutdownHook)
        } catch (_: IllegalStateException) {
            // JVM 正在退出
        }

        val h = handle
        if (h == 0L) return

        // 1. 先关闭输入管道并 ClosePseudoConsole（在读线程仍排空输出管道时调用，防止死锁）
        synchronized(writeLock) {
            ConPtyNative.nativeClosePseudoConsole(h)
        }

        // 2. 等待读线程自然读完 EOF 退出（最多 500ms）
        readerThread?.let { t ->
            if (t !== Thread.currentThread()) {
                try {
                    t.join(500)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
        }

        // 3. 释放输出管道、Job Object（内核回收进程树）、进程/线程句柄与 native 上下文
        handle = 0L
        ConPtyNative.nativeFree(h)
    }

    companion object {
        fun defaultShellCommand(): String {
            // 1. 优先查找 PATH 中的 pwsh.exe（用 Files.exists 兼容 WindowsApps App Execution Alias 重解析点）
            val pathEnv = System.getenv("PATH") ?: ""
            for (rawDir in pathEnv.split(';')) {
                val dir = rawDir.trim().trim('"')
                if (dir.isEmpty()) continue
                val candidate = try {
                    java.nio.file.Paths.get(dir, "pwsh.exe")
                } catch (_: Exception) {
                    continue
                }
                if (java.nio.file.Files.exists(candidate)) {
                    return "pwsh.exe"
                }
            }
            // 2. 兜底常见 PowerShell 7 安装路径
            val fallbackPaths = listOfNotNull(
                System.getenv("ProgramFiles")?.let { "$it\\PowerShell\\7\\pwsh.exe" },
                System.getenv("LOCALAPPDATA")?.let { "$it\\Microsoft\\WindowsApps\\pwsh.exe" },
            )
            for (p in fallbackPaths) {
                if (java.nio.file.Files.exists(java.nio.file.Paths.get(p))) {
                    return "\"$p\""
                }
            }
            return "powershell.exe"
        }
    }
}
