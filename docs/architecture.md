# WinTerm Compose — Architecture

## Module Layout
- `com.winterm.pty`: Win32 ConPTY JNA 绑定、Job Object 进程树管理、管道读写线程。
- `com.winterm.core`: 纯 Kotlin 核心逻辑，零 UI / OS 依赖，支持 100% 单元测试。
  - `core.vt`: Paul Williams VT500 状态机与 UTF-8 增量解码。
  - `core.model`: 位打包 `TerminalCell`、色彩体系、文本样式、光标状态。
  - `core.buffer`: 主/备屏、Pending Wrap、10,000 行环形 Scrollback、稀疏 Grapheme 侧表、脏行版本号。
  - `core.unicode`: East Asian Width (`wcwidth`) 与宽字符/Emoji 占位计算。
- `com.winterm.render`: Skia 自绘引擎（`FontManager` DPI 对齐度量、`RowRenderCache` 视口 LRU、`VectorGlyphs`、`TerminalRenderer`）。
- `com.winterm.input`: 键盘 VT 编码器（含 `DECCKM`）、鼠标选区管理、IME 集成。
- `com.winterm.ui`: Compose Desktop 壳层（`MainWindow`、`TerminalView`、`Theme`）。

## Key Decisions
1. **单 `Canvas` 直调 Skia**：避免 Compose 节点树在数千单元格上的布局与重组开销。
2. **官方 `libghostty-vt 1.0.2` (Zig 原生 C ABI) + 纯 JNI 批量导出（零 JNA 依赖）**：通过 `E:\devtools\VSBuildTools` 编译的单一 `winterm_native.dll`（`conpty_jni.c` + `ghostty_jni.c`）直接链接 `ghostty-vt.lib` 与 `kernel32.lib`；整帧 50×150 满屏 7,500 格全脏合并为 **1 次 JNI 调用**（实测 P50 = `0.186 ms`），彻底消除跨边界热点并移除全部 JNA JAR。
3. **纯 JNI Win32 ConPTY + Job Object**：通过 `JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE` 杜绝僵尸进程树；关闭 ConPTY 时保持输出读线程排空直到 EOF 避免死锁；启用 `GHOSTTY_TERMINAL_OPT_RESIZE_PULL_SCROLLBACK = false`。
4. **物理像素 DPI 对齐 + 视口 LRU `RowRenderCache` + 矢量自绘**：消除高分屏 1px 白缝/文字发虚，并限制 Skia 堆外内存占用。
5. **窗口级 AWT 键盘 + Compose `TextInputService` IME 桥接**：绕开 `onPreviewKeyEvent` 丢弃 `KEY_TYPED` 的限制，同时复用 `SkiaLayer` 原生 AWT `InputMethodRequests` 实现中文候选框光标跟随与内联 Preedit 绘制。
