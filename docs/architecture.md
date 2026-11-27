# WinTerm Compose — Architecture & Reuse Guide

## 1. Overall Three-Layer Architecture

本项目严格解耦为三层，使终端内核、系统 PTY 与 GPU 渲染彼此独立，方便后续其他项目按需抽取复用：

```text
[Layer 1: OS Process & PTY I/O]   com.winterm.pty + native/jni/conpty_jni.c
  • 微软官方 conpty.dll + OpenConsole.exe (v1.25.261109001, 自动回退 kernel32)
  • 256 KB 输出管道 + 128 KB DirectByteBuffer 零拷贝读线程 + Win32 Job Object 进程树回收
        │  feedDirect(ByteBuffer, 0, len)  — 零 malloc / 零拷贝
        ▼
[Layer 2: VT Protocol & State]    com.winterm.core.ghostty + native/jni/ghostty_jni.c
  • 官方 libghostty-vt 1.0.2 (Zig 原生 DLL, 无 I/O、无 UI、跨平台无关)
  • 两阶段最小持锁同步 (nativeBeginUpdate → 释放锁 → nativeEndUpdateAndReadDirtyDirect)
  • 6 组预分配 DirectByteBuffer 单次 JNI 导出整屏全部脏行 (7,500 格 P50 = 0.152 ms)
        │  ViewportSnapshot (不可变帧快照 + 64-bit 全局单调 rowVersion)
        ▼
[Layer 3: Skia GPU & Desktop UI]  com.winterm.render + com.winterm.input + com.winterm.ui
  • 单 Canvas 直调 Skia (DirectWrite SUBPIXEL_ANTI_ALIAS + 物理像素 DPI 对齐)
  • 固定 256 行 LRU RowRenderCache (TextBlob) + VectorGlyphs 矢量手绘
  • AWT 窗口级键鼠 / IME 候选框跟随 / 文件拖拽 DropTarget / 外观配置持久化
```

---

## 2. Module Layout & Responsibilities

| 包 / 目录 | 职责 | 复用性 |
| :--- | :--- | :--- |
| `native/jni/` (`conpty_jni.c`, `ghostty_jni.c`, `build_jni.bat`) | 纯 Win32 C JNI 桥接，MSVC x64 编译产出 `winterm_native.dll` | 直接复用 DLL 或随项目编译 |
| `native/libghostty-vt/` | 官方 `libghostty-vt 1.0.2` 头文件与导入库 | 重新编译 `winterm_native.dll` 时使用 |
| `src/main/resources/win32-x86-64/` | 运行时 4 个原生二进制：`OpenConsole.exe`、`conpty.dll`、`ghostty-vt.dll`、`winterm_native.dll` | 直接打入宿主项目 resources |
| `com.winterm.nativebridge` | `NativeLoader`：将 4 个原生文件解压至同一临时目录并按依赖顺序 `System.load` | 必选基础设施 |
| `com.winterm.pty` | `PtyConnector` 接口、`ConPtyNative`、`ConPtyProcess`（含 `pwsh.exe` 优先探测、Job Object 防僵尸、防死锁关闭） | 可替换为 SSH / Linux PTY 实现 |
| `com.winterm.core.ghostty` | `GhosttyNative`、`GhosttyTerminalEngine`（零拷贝喂流、两阶段快照、DEC 2026 暂缓、选区文本提取、跨行 URL 匹配、视口搜索） | 核心终端引擎，零 UI 依赖 |
| `com.winterm.core.model` / `buffer` | `ViewportSnapshot`、`RowSnapshot`、`TerminalColor`、`CellAttr`、`CursorState`、`SearchMatch`（以及早期纯 Kotlin `VtParser` 备选实现） | 共享数据模型 |
| `com.winterm.render` | `FontManager`（全量本机等宽字体扫描 + DPI 物理像素对齐）、`RowRenderCache`（256 行 LRU `TextBlob`）、`VectorGlyphs`、`TerminalRenderer` | 核心 Skia 渲染层，零业务耦合 |
| `com.winterm.input` | `KeyEncoder`、`SelectionManager`、`ImeHandler`、`FileDropFormatter` | 键鼠 / IME / 拖拽交互工具 |
| `com.winterm.ui` | `TerminalSession`（单会话封装）、`TerminalView`（可嵌入 Composable 组件）、`Theme`、`AppSettings`、`SettingsPanel`、`MainWindow` | `TerminalSession` + `TerminalView` 可直接嵌入任意 Compose Desktop 页面 |

---

## 3. Key Architecture Decisions (What & Why)

1. **采用官方 `libghostty-vt 1.0.2`（Zig）替代手搓 VT 解析器**
   - *What*：使用 `libghostty-vt` 负责全部 VT500/XTerm/Grapheme/Scrollback/Reflow/脏行追踪。
   - *Why*：手搓解析器难以 100% 覆盖现代 AI CLI（Claude Code / agy / Codex）的复杂边界协议；`libghostty-vt` 经 Ghostty 与 JetBrains 实战验证，且 Zig SIMD 解析吞吐达 `442.4 MB/s`。
2. **纯 JNI + `DirectByteBuffer` 零拷贝，彻底移除 JNA、禁止 `*Critical`**
   - *What*：所有高频热路径（ConPTY 读流、VT 写入、整屏脏行导出）全部复用 `ByteBuffer.allocateDirect` + `GetDirectBufferAddress`，移除 `jna` / `jna-platform`，且不使用 `Get*ArrayElements` 或 `GetPrimitiveArrayCritical`。
   - *Why*：G1GC / ZGC 下 `Get*ArrayElements` 会在每次调用时隐式执行 `malloc + memcpy + free`（每帧 ~105 KB），而 `*Critical` 会触发 GC Locker 阻塞 GC；`DirectByteBuffer` 方案将 30 MB 吞吐从 `323.5 MB/s` 提升至 `442.4 MB/s`，7,500 格全脏导出降至 `P50 = 0.152 ms`。
3. **打包微软官方 `conpty.dll + OpenConsole.exe` 替代系统内置 `conhost.exe`**
   - *What*：`NativeLoader` 将 `OpenConsole.exe` 与 `conpty.dll` 解压至同一目录，`conpty_jni.c` 优先解析 `ConptyCreatePseudoConsole` 等符号（异常时回退 `kernel32`），并将管道缓冲调优至 256 KB。
   - *Why*：Windows 系统内置 `conhost.exe` 存在 ~42 MB/s 的重序列化天花板；切换至 `OpenConsole.exe` 后实机 3D 真彩色压测直接从 `281 FPS / 42.2 MB/s` 跃升至 `431.6 FPS / 66.3 MB/s`（与 Windows Terminal `67.2 MB/s` 持平）。
4. **单 `Canvas` 直调 Skia + 物理像素对齐 + 256 行 LRU `RowRenderCache` + `VectorGlyphs`**
   - *What*：绕过 Compose 节点树，按行缓存 `TextBlob` 并用 `AtomicLong` 全局 `rowVersion` 判定命中，方块与制表符用 Skia 矢量绘制，渲染时使用 `clipRect + drawRect`（禁用 `canvas.clear()`）。
   - *Why*：避免数千单元格重组开销与高分屏发虚/白缝；256 行固定 LRU 上限保证超长对话下堆外内存恒定不泄漏。
5. **遵循 `DEC 2026`（Synchronized Output）帧提交暂缓**
   - *What*：`captureViewportSnapshot()` 检测到 `DEC 2026` 开启时暂缓提交（80 ms 超时兜底），VSync 循环按 `snapshot.generation` 重试。
   - *Why*：防止现代 TUI 批量清屏 + 重绘时渲染出半截中间态造成闪烁。
6. **窗口级 AWT 键鼠 + `TextInputService` IME + `DropTarget`**
   - *What*：通过 `KeyboardFocusManager` 捕获完整 `KEY_PRESSED` + `KEY_TYPED`，结合 `LocalTextInputService` 同步光标像素矩形实现中文候选框跟随，并通过 `Window.dropTarget` 接入文件拖拽。
   - *Why*：Compose Desktop `onPreviewKeyEvent` 会丢弃 `KEY_TYPED` 且未暴露 AWT 文件拖拽接口。

---

## 4. Reuse & Embedding Guide（后续项目集成指南）

当你把本项目的终端能力嵌入到另一个 **Compose Multiplatform Desktop / Kotlin JVM** 项目时，最小集成清单如下：

### 4.1 需要拷贝/抽成子模块的目录
1. **原生运行时资源**（放入宿主 `src/main/resources/win32-x86-64/`）：
   - `OpenConsole.exe`、`conpty.dll`、`ghostty-vt.dll`、`winterm_native.dll`
2. **Kotlin 核心源码**（可直接拆成独立 Gradle 模块 `:winterm-core`）：
   - `com.winterm.nativebridge.*`
   - `com.winterm.pty.*`
   - `com.winterm.core.ghostty.*`、`com.winterm.core.model.*`、`com.winterm.core.buffer.TerminalRow.kt` / `TerminalSearch.kt`
   - `com.winterm.render.*`
   - `com.winterm.input.*`
   - `com.winterm.ui.TerminalSession.kt`、`TerminalView.kt`、`Theme.kt`（以及可选的 `AppSettings.kt` / `SettingsPanel.kt`）

### 4.2 宿主项目最小嵌入示例
```kotlin
val session = remember {
    TerminalSession(
        commandLine = ConPtyProcess.defaultShellCommand(), // 自动优先 pwsh.exe
        workingDirectory = projectDir,
        onTitleChanged = { title -> /* 更新宿主标签标题 */ },
        onProcessExit = { code -> /* 处理子进程退出 */ },
    )
}
DisposableEffect(session) { onDispose { session.close() } }

TerminalView(
    session = session,
    hostWindow = window,              // 传入 ComposeWindow 以启用键盘/拖拽/IME
    theme = TerminalTheme.OneDark,    // 或 settings.resolveTheme()
    fontFamily = "Maple Mono NL NF CN",
    fontSizePx = 15f,
    isInputEnabled = isTerminalFocused,
    modifier = Modifier.fillMaxSize(),
)
```

### 4.3 宿主项目构建配置注意事项
- **依赖**：仅需 Compose Desktop（自带 Skiko/Skia），**零 JNA 依赖**。
- **JVM 推荐参数**：`-XX:+UseZGC -XX:+ZGenerational -Xmx512m`（与零拷贝 JNI 配合实现亚毫秒 GC 停顿）。
- **ProGuard 规则**：直接复用本仓库根目录的 `proguard-rules.pro`（保留 `ConPtyNative` / `GhosttyNative` native 方法及 `GhosttyTerminalEngine.onNativeResponse` / `onNativeTitleChanged` 供 C 回调）。
- **如需修改 C 代码**：修改 `native/jni/*.c` 后执行 `cmd.exe /c native\jni\build_jni.bat`（依赖 MSVC x64 BuildTools）即可刷新 `winterm_native.dll`。
