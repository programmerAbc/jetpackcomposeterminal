# Lessons Learned

记录本项目技术验证过程中沉淀的长期有效经验与避坑点，供后续项目直接复用。

## Lesson: Windows ConPTY 子进程重定向与输出管道 EOF 机制
### Problem
在已有控制台的父进程（如 Gradle Test Executor）中通过 ConPTY 创建子进程时：
1. 若未设置 `STARTUPINFOEXW.StartupInfo.dwFlags = STARTF_USESTDHANDLES`（且标准句柄置空），子进程可能直接继承父进程控制台句柄，导致输出泄漏到父进程 stdout 而非 ConPTY 输出管道；
2. 子进程退出后，ConPTY 背后的主机进程仍持有输出管道写端，若宿主不主动调用 `ClosePseudoConsole`，读线程会永久阻塞在 `ReadFile` 无法收到 EOF。
### Root Cause
Windows `CreateProcessW` 默认在未指定 `STARTF_USESTDHANDLES` 时继承当前控制台的标准句柄；且 ConPTY 伪控制台的生命周期独立于首个子进程。
### Solution
1. 设置 `startupInfoEx.StartupInfo.dwFlags = STARTF_USESTDHANDLES`（`hStdInput/Output/Error` 保持 `NULL`）；
2. 启动独立 `winterm-conpty-waiter` 守护线程阻塞在 `WaitForSingleObject(hProcess, INFINITE)`，子进程退出后自动调用 `close()`（关闭输入管道 + `ClosePseudoConsole`），触发输出管道 EOF 使读线程优雅退出并回调 `onExit`。
### Prevention
任何新增 PTY 启动路径或关闭逻辑都必须通过真实 Windows 集成测试 `ConPtyProcessTest` 回归验证（确认输出进入终端引擎且进程退出后读线程在 1 秒内自然退出）。

## Lesson: Windows 系统自带 `conhost.exe` 存在 ~42 MB/s 吞吐天花板，需打包 `conpty.dll + OpenConsole.exe`
### Problem
即使底层 `libghostty-vt` 吞吐已达 `442.4 MB/s`，实机跑全屏 24-bit TrueColor 3D 终端压测时，无论窗口多大，吞吐始终被钉死在 `~40–42 MB/s`（明显落后于 Windows Terminal 的 `67.2 MB/s`）。
### Root Cause
直接调用 `kernel32!CreatePseudoConsole` 时，Windows 会拉起系统内置旧版 `C:\Windows\System32\conhost.exe`，它将所有 incoming VT 序列先解析进传统控制台缓冲再重新序列化输出，存在 ~42 MB/s 的性能上限；此外 `CreatePipe(..., 0)` 默认仅 4 KB 管道缓冲，进一步放大系统调用次数。
### Solution
1. 引入微软官方稳定版 NuGet 包 `Microsoft.Windows.Console.ConPTY`（`1.25.261109001`）中的 `conpty.dll` 与 `OpenConsole.exe`，打包到同一资源目录并由 `NativeLoader` 解压到同一临时目录加载；
2. `conpty_jni.c` 优先通过 `GetModuleHandleW(L"conpty.dll")` 动态解析 `ConptyCreatePseudoConsole` / `ConptyResizePseudoConsole` / `ConptyClosePseudoConsole`（失败时回退 `kernel32`）；
3. 将 `CreatePipe` 输出管道缓冲调大至 `256 KB`（输入 `64 KB`），读线程 `DirectByteBuffer` 调大至 `128 KB`。实机 3D 吞吐从 `42.2 MB/s` 跃升至 `66.3 MB/s`（`431.6 FPS`，追平 Windows Terminal 98.7%）。
### Prevention
后续在 Windows 上构建高性能终端产品时，**必须随应用分发稳定版 `conpty.dll + OpenConsole.exe`**（避免拉取 `-preview` 预览版），并显式指定 ≥ 256 KB 管道缓冲。

## Lesson: JNI 热路径严禁使用 `Get*ArrayElements`（隐藏 `malloc`/`memcpy`/`free`）与 `*Critical`，改用 `DirectByteBuffer` 零拷贝
### Problem
将 JNA 切换为初版纯 JNI 后，`libghostty-vt` 30 MB 吞吐不升反降（从 `376.3 MB/s` 降到 `323.5 MB/s`），且每帧脏行导出存在约 105 KB 的隐式堆外拷贝。
### Root Cause
在 G1GC / ZGC 下，JNI 的 `GetByteArrayElements` / `GetIntArrayElements` / `GetShortArrayElements` 无法原地 pin Java 数组，JVM 底层会在 C 堆上执行 `malloc` + `memcpy`，并在 `Release*ArrayElements` 时再次 `memcpy` 回 Java 堆并 `free`；而 `GetPrimitiveArrayCritical` 会触发 GC Locker 阻塞 GC。
### Solution
1. ConPTY 读流与 `libghostty-vt` 写入链路改用预分配的 `ByteBuffer.allocateDirect(128 * 1024)` + JNI `GetDirectBufferAddress`，实现 `ReadFile` → `ghostty_terminal_vt_write` **全链路零 `malloc`、零拷贝**；
2. 帧快照导出的 6 个传输缓冲（`dirtyRows`/`wrappedRows`/`codePoints`/`fg`/`bg`/`attrs`）改为预分配 `DirectByteBuffer` + `IntBuffer`/`ShortBuffer` 视图，JNI 侧通过 `GetDirectBufferAddress` 直接写入，且对短行/空行尾格强制填零防止复用残留；
3. 小包 `ByteArray` 兜底路径（`nativeWrite` / `nativeVtWrite`）使用 C 栈上定长缓冲区 + `GetByteArrayRegion`，不触发堆分配。优化后吞吐提升至 **`442.4 MB/s`**，7,500 格全脏导出降至 **`P50 = 0.152 ms`**。
### Prevention
任何新增 JNI 高频热路径禁止调用 `Get*ArrayElements`、`GetPrimitiveArrayCritical` 或每帧 `malloc`/`free`；优先复用 `DirectByteBuffer` + `GetDirectBufferAddress`（或小包栈缓冲 + `Get*ArrayRegion`）。

## Lesson: Compose Desktop `onPreviewKeyEvent` 不分发 `KEY_TYPED`
### Problem
在 `Canvas` 上使用 Compose 的 `Modifier.onPreviewKeyEvent` 拦截键盘事件时，仅能收到 `KEY_PRESSED` / `KEY_RELEASED`，不会收到 AWT `KEY_TYPED`，导致终端无法接收普通字符输入。
### Root Cause
Compose Multiplatform Desktop 的键盘事件管线只将 AWT `KEY_PRESSED` / `KEY_RELEASED` 映射为 `KeyEventType.KeyDown` / `KeyUp`，过滤掉了 `KEY_TYPED`。
### Solution
在 `TerminalView` 中通过 `KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher` 注册窗口级 AWT 拦截器（校验 `hostWindow.isActive` 且在 `imeHandler.isComposing` 时让出），同时完整捕获 `KEY_PRESSED` 与 `KEY_TYPED`，并在 `DisposableEffect.onDispose` 中注销。
### Prevention
桌面端终端的键盘/IME 原始输入统一对接 AWT 窗口级分发或 `InputMethodRequests`，避免依赖 Compose 过滤后的 `KeyEvent`。

## Lesson: Skia `canvas.clear()` 擦除同窗口 Compose 兄弟组件 + 行缓存撞号 + ConPTY Resize 抖动
### Problem
1. 在 `Canvas { drawIntoCanvas { skiaCanvas.clear(...) } }` 中调用 `clear()` 会清空整个窗口底层 Skia Surface，把同一窗口顶部已绘制的 34dp 标签栏全部擦黑覆盖；
2. `TerminalRow.version` 按行各自从 `1L` 递增，滚屏或 TUI 重绘后不同行移到同一 `absRow` 且 `version` 碰巧相等时，`RowRenderCache` 误命中旧行导致残影；
3. 拖拽窗口边框时无防抖高频调用 `ResizePseudoConsole`，导致 ConPTY 异步喷出数十份旧列宽重绘流与本地 Reflow 互相打架，出现严重抖动与拖影。
### Root Cause
Skia `clear()` 覆盖整帧缓冲；局部行版本号不具备跨行唯一性；Windows ConPTY 每次 resize 都会异步回放整屏 VT 重绘序列。
### Solution
1. 在 `TerminalRenderer.render` 中使用 `canvas.clipRect(bounds)` + `canvas.drawRect(bounds, bgPaint)` 替代 `canvas.clear()`；
2. `TerminalRow.version` 改为全进程单调递增 64-bit `AtomicLong`；
3. `TerminalView` 中对 `session.resize` 增加 90ms `delay` 防抖，并在 `libghostty-vt` 中设置 `GHOSTTY_TERMINAL_OPT_RESIZE_PULL_SCROLLBACK = false`。
### Prevention
Compose `Canvas` 自绘永不调用 `skiaCanvas.clear()`；任何按行索引缓存的渲染结构必须使用全局唯一 64-bit 版本号；与 ConPTY 尺寸同步必须做防抖。

## Lesson: Compose Desktop `Window(state = WindowState(...))` 未 remember 导致每次重组强制重置窗口大小
### Problem
窗口最大化或用户手动调整大小后，只要启动 TUI 发送 `OSC 0/2` 修改窗口标题，或切换主题/搜索，窗口就会立刻退出最大化并强制跳回初始 `1180 × 740`。
### Root Cause
`MainWindow` 中直接把 `state = WindowState(...)` 写在重组作用域内而未使用 `rememberWindowState(...)`，每次重组都会创建新的 `WindowState` 实例覆盖用户当前窗口尺寸和最大化状态。
### Solution
使用 `val windowState = rememberWindowState(width = 1180.dp, height = 740.dp)` 并在 `Window(state = windowState)` 中复用。
### Prevention
Compose Desktop 的 `WindowState` 必须始终通过 `rememberWindowState` 创建，禁止在 `Window(...)` 参数中直接构造 `WindowState(...)`。

## Lesson: WindowsApps 应用执行别名（如 `pwsh.exe`）在 Java 中 `File.isFile` 返回 `false`
### Problem
用户本机已通过 Microsoft Store 安装 PowerShell 7（位于 `%LOCALAPPDATA%\Microsoft\WindowsApps\pwsh.exe`），但 `File(dir, "pwsh.exe").isFile` 返回 `false`，导致默认 Shell 回退为旧版 Windows PowerShell 5.1。
### Root Cause
Windows Store 的 App Execution Alias 是 0 字节 NTFS 重解析点（Reparse Point），Java 旧版 `java.io.File.isFile()` 无法将其识别为常规文件。
### Solution
改用 `java.nio.file.Files.exists(Paths.get(dir, "pwsh.exe"))` 探测 `PATH` 与常见安装目录。
### Prevention
在 Windows 上探测任何可能通过 Microsoft Store / Winget 安装的可执行文件（`pwsh.exe`、`wt.exe`、`python.exe` 等）时，一律使用 `Files.exists`，避免使用 `File.isFile`。
