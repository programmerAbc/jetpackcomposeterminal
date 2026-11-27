## Completed
- **全面切换为纯 JNI + `DirectByteBuffer` 零拷贝架构，100% 移除 JNA（`jna` + `jna-platform`）并消除全部热路径隐式 `malloc`/`free`**：
  - `native/jni/conpty_jni.c`：纯 Win32 C 实现 ConPTY + Job Object 进程树回收与防死锁关闭；优先通过 `GetModuleHandleW(L"conpty.dll")` 加载微软官方稳定版 **`Microsoft.Windows.Console.ConPTY 1.25.261109001`（`conpty.dll` + `OpenConsole.exe`）** 绕过系统旧版 `conhost.exe` 42 MB/s 瓶颈（不可用时自动回退 `kernel32`）；输出管道缓冲 **256 KB**（输入 **64 KB**）；新增 `nativeReadDirect`（`GetDirectBufferAddress` 直接 `ReadFile`，零 `malloc`、零拷贝）；
  - `native/jni/ghostty_jni.c` + `GhosttyTerminalEngine.kt` + `TerminalView.kt`：补齐空行/短行尾格零填充、精确 `(expectedCols, expectedRows)` 尺寸变化校验与 **`DEC 2026` 同步刷新暂缓提交（80ms 超时兜底）**，防止 TUI 批量清屏重绘产生残影与闪烁；
  - `src/main/kotlin/com/winterm/nativebridge/NativeLoader.kt`：将 `OpenConsole.exe`、`conpty.dll`、`ghostty-vt.dll`、`winterm_native.dll` 解压到同一临时目录并按依赖顺序加载；
  - `native/jni/ghostty_jni.c`：直接 `#include <ghostty/vt.h>` 链接官方 `ghostty-vt.lib`；新增 `nativeVtWriteDirect`（`GetDirectBufferAddress` 直接送入 `ghostty_terminal_vt_write`，零 `malloc`、零拷贝）；将 `nativeEndUpdateAndReadDirty` 升级为 `nativeEndUpdateAndReadDirtyDirect`，把 6 组 `Get*ArrayElements`/`Release*ArrayElements` 全部替换为 `DirectByteBuffer` + `GetDirectBufferAddress`（彻底消除每帧 ~105 KB 隐藏 `malloc`/`memcpy`/`free`）；
  - `native/jni/build_jni.bat`：通过 `E:\devtools\VSBuildTools` MSVC x64 零警告编译产出 `src/main/resources/win32-x86-64/winterm_native.dll`；
  - `src/main/kotlin/com/winterm/ui/TerminalView.kt` + `GhosttyTerminalEngine.kt` + `FileDropFormatter.kt`：新增 **智能 `Ctrl+C` / `Ctrl+V` 与智能右键**（有选区时 `Ctrl+C` / 右键复制并清除选区，无选区时 `Ctrl+C` 发 `SIGINT`、右键与 `Ctrl+V` 直接粘贴）、**增强 `Ctrl+鼠标左键` 打开链接**（支持跨行软折行长 URL、`www.` 自动补全 `https://`、按住 `Ctrl` 悬停手型光标、`rundll32` 兜底打开浏览器）与 **文件/文件夹拖拽自动输入绝对路径**。
  - `src/main/kotlin/com/winterm/ui/AppSettings.kt` + `SettingsPanel.kt` + `MainWindow.kt` + `FontManager.kt` + `ConPtyProcess.kt`：新增 **外观设置面板（`⚙` / `Ctrl+,`）**，支持切换主题、修改背景色（8 种预设 + 自定义 `#RRGGBB` + 恢复默认）、动态全量扫描本机已安装的等宽字体（含 `Maple Mono NL NF CN` 等带中文编程字体，可滚动列表 + 自定义字体名）、调节文字大小（`10~28px`），所有配置自动持久化至 `~/.winterm-compose/settings.properties`；修复 `ConPtyProcess.defaultShellCommand()` 使用 `Files.exists` 识别 WindowsApps 重解析点，默认优先启动 **PowerShell 7 (`pwsh.exe`)**。
  - `ConPtyProcess.kt` / `TerminalSession.kt` / `GhosttyTerminalEngine.kt`：实现 `ConPTY ReadFile` → `DirectByteBuffer(128KB)` → `libghostty-vt` 全链路零拷贝，以及渲染帧快照 6 组 `DirectByteBuffer` 复用。

## In Progress
- 无（全量测试、ProGuard 7.6.1 与 `:createReleaseDistributable` 已全部通过）。

## Next Steps
- 在已启动的 `WinTermCompose.exe` 中运行 `.\tools\pelican_bike_3d.exe` 体验实时 3D 鹈鹕骑单车 24-bit TrueColor 高帧率演示。

## Risks
- 后续修改 `native/jni/*.c` 后需重新运行 `native\jni\build_jni.bat` 刷新 `src/main/resources/win32-x86-64/winterm_native.dll`。

## Changed Files
- `native/jni/conpty_jni.c`
- `native/jni/ghostty_jni.c`
- `native/jni/build_jni.bat`
- `src/main/resources/win32-x86-64/winterm_native.dll`
- `src/main/kotlin/com/winterm/nativebridge/NativeLoader.kt`
- `src/main/kotlin/com/winterm/pty/ConPtyNative.kt`
- `src/main/kotlin/com/winterm/pty/ConPtyProcess.kt`
- `src/main/kotlin/com/winterm/ui/TerminalSession.kt`
- `src/main/kotlin/com/winterm/core/ghostty/GhosttyNative.kt`
- `src/main/kotlin/com/winterm/core/ghostty/GhosttyTerminalEngine.kt`
- `src/test/kotlin/com/winterm/core/ghostty/GhosttyTerminalEngineTest.kt`
- `gradle/libs.versions.toml`, `build.gradle.kts`, `proguard-rules.pro`
- 删除：`Win32ConPty.kt`, `GhosttyVtLib.kt`
- `docs/architecture.md`, `lessons.md`, `handoff.md`

## Verification
- `cmd.exe /c native\jni\build_jni.bat`：**通过**（MSVC x64 零警告产出 `winterm_native.dll`）。
- `.\gradlew.bat test --rerun-tasks --tests com.winterm.core.ghostty.GhosttyTerminalEngineTest --info`：**通过**：
  - **`libghostty-vt 1.0.2` 零拷贝 `DirectByteBuffer` JNI 端到端吞吐**：**`442.4 MB/s`**（30 MB 彩色流耗时 `0.068 s`，较旧 JNI `323.5 MB/s` 提升 **+36.8%**，较 JNA `376.3 MB/s` 提升 **+17.6%**）
  - **纯 JNI 零拷贝 50×150 全屏 7,500 格全脏单次批量读取**：**`P50 = 0.152 ms` / `P95 = 0.249 ms`**
- `.\gradlew.bat test proguardReleaseJars`：**通过**（全量测试 + ProGuard 7.6.1 字节码优化全绿）。

## Resume Context
项目已全面升级为纯 JNI + `DirectByteBuffer` 全链路零拷贝、热路径零 `malloc`/`free`（`winterm_native.dll` + `ghostty-vt.dll` + Skia GPU + 分代 ZGC），30 MB 吞吐达 `442.4 MB/s`，全屏 7,500 格全脏读取 `P50 = 0.152 ms`。
