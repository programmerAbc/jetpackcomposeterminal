## Completed
- **`WinTerm Compose v1.0.0` 技术验证原型定版并提交 Git 仓库（`main` 分支 + `v1.0.0` 标签）**：
  - **I/O 层（`conpty_jni.c` + `NativeLoader.kt` + `ConPtyProcess.kt`）**：纯 Win32 C JNI + 微软官方稳定版 `Microsoft.Windows.Console.ConPTY 1.25.261109001`（`conpty.dll` + `OpenConsole.exe`）+ 256 KB 输出管道 + 128 KB `DirectByteBuffer` 零拷贝读流 + Job Object 进程树回收 + 默认优先启动 PowerShell 7（`pwsh.exe`）。
  - **内核层（`ghostty_jni.c` + `GhosttyTerminalEngine.kt`）**：官方 `libghostty-vt 1.0.2`（Zig 原生 DLL）+ 零拷贝 `DirectByteBuffer` JNI（热路径零 `malloc`/`free`、零 JNA、零 `*Critical`）+ 两阶段最小持锁同步 + `DEC 2026` 同步输出帧暂缓（80 ms 兜底）+ 空行/短行尾格零填充。
  - **渲染与桌面层（`FontManager.kt` + `RowRenderCache.kt` + `VectorGlyphs.kt` + `TerminalRenderer.kt` + `TerminalView.kt` + `MainWindow.kt` + `SettingsPanel.kt` + `AppSettings.kt`）**：
    - Skia DirectWrite 亚像素抗锯齿 + 物理像素 DPI 对齐 + 256 行 LRU `TextBlob` 缓存 + 矢量方块/制表符；
    - 多标签页、右侧可拖拽滚动条、历史搜索（`Ctrl+Shift+F`）、中文 IME 光标跟随与内联 Preedit；
    - 智能 `Ctrl+C` / `Ctrl+V`（含剪贴板图片透传 `0x16` 给 Claude Code）、智能右键复制/粘贴、增强 `Ctrl+鼠标左键` 打开链接（支持折行长 URL 与手型光标）、文件/文件夹拖拽自动输入绝对路径；
    - 外观设置面板（`⚙` / `Ctrl+,`）：3 套主题、背景色预设与 `#RRGGBB` 自定义、动态全量扫描本机等宽字体（含 `Maple Mono NL NF CN`）、字号调节与 `~/.winterm-compose/settings.properties` 持久化。
  - **压测演示工具（`tools/pelican_bike_3d.c`）**：纯 C 24-bit TrueColor 3D 鹈鹕骑单车实时软光栅演示。
  - **5 份项目知识文档全部定版并面向后续项目复用整理完毕**：`docs/spec.md`、`docs/architecture.md`（含完整复用与嵌入指南）、`plans.md`、`lessons.md`、`handoff.md`。

## In Progress
- 无（`v1.0.0` 技术验证阶段已圆满收官）。

## Next Steps
- 在后续目标项目中按 [docs/architecture.md](docs/architecture.md) 第 4 节「Reuse & Embedding Guide」抽离 `:winterm-embed` 子模块（含 `win32-x86-64` 4 个原生库、`NativeLoader`、`pty`、`core.ghostty`、`render`、`input`、`TerminalSession`、`TerminalView`）直接嵌入使用。
- 如需推送本仓库至远端：`git remote add origin <url> && git push -u origin main --tags`。

## Risks
- 修改 `native/jni/*.c` 后需运行 `cmd.exe /c native\jni\build_jni.bat`（依赖 MSVC x64 BuildTools）刷新 `src/main/resources/win32-x86-64/winterm_native.dll`。
- 后续宿主项目若启用 ProGuard/R8，务必合入根目录 `proguard-rules.pro` 中的 JNI 与 C 回调保留规则。

## Changed Files
- 全量已纳入 Git `main` 分支（标签 `v1.0.0`），核心文档：`docs/spec.md`、`docs/architecture.md`、`plans.md`、`lessons.md`、`handoff.md`。

## Verification
- `cmd.exe /c native\jni\build_jni.bat`：**通过**（MSVC x64 零警告产出 `winterm_native.dll`）。
- `.\gradlew.bat test --rerun-tasks --tests com.winterm.core.ghostty.GhosttyTerminalEngineTest --info`：**通过**：
  - **`libghostty-vt 1.0.2` 零拷贝 `DirectByteBuffer` JNI 30 MB 彩色流端到端吞吐**：**`442.4 MB/s`**（`0.068 s`）
  - **50×150 全屏 7,500 格全脏单次 JNI 批量读取**：**`P50 = 0.152 ms` / `P95 = 0.249 ms`**
  - **`OpenConsole.exe` 真实 Ink `eraseLines` 清屏集成测试**：**通过**（零残影）
- `.\gradlew.bat test proguardReleaseJars`：**通过**（全量 39 个测试 + ProGuard 7.6.1 全绿）。
- `.\gradlew.bat createReleaseDistributable`：**通过**（产出独立 `WinTermCompose.exe`）。
- 实机 3D 真彩色压测（`pelican_bike_3d.exe`，`180×86px`）：**`431.6 FPS / 2.4 ms / 66.3 MB/s`**（对比 Windows Terminal `67.2 MB/s`、`xterm.js` `35.3 MB/s`）；实机验证 `Claude Code` 与 `agy` CLI 均正常。

## Resume Context
本项目（`WinTerm Compose v1.0.0`）已完成 Windows 11 高性能终端全链路技术验证并定版入库。后续要在其他项目中复用时，直接阅读 `docs/architecture.md` 第 4 节「Reuse & Embedding Guide」与 `lessons.md` 即可零踩坑接入。
