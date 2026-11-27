# WinTerm Compose — Product Specification

## Overview
Windows 11 高性能终端模拟器技术验证原型（`winterm-compose` / `v1.0.0`），基于 **Compose Multiplatform Desktop 1.12.0 + Skia GPU + Windows ConPTY（微软官方 `OpenConsole.exe`）+ 官方 `libghostty-vt 1.0.2`（Zig C ABI）+ 纯 JNI 零拷贝桥接**。

> **项目定位**：本项目是一次端到端技术验证（PoC）与可复用终端组件沉淀，目标是验证 JVM / Compose Desktop 能否在 Windows 11 上达到原生 C++ 旗舰终端（Windows Terminal）同级性能与细腻度，并为后续其他产品直接嵌入终端能力提供可复用底座。

## Core Requirements
1. **Windows ConPTY 进程与 I/O 层**：
   - 纯 JNI（`conpty_jni.c`）对接 Windows ConPTY，优先加载微软官方 `Microsoft.Windows.Console.ConPTY 1.25.261109001`（`conpty.dll` + `OpenConsole.exe`），不可用时自动回退系统 `kernel32`；
   - 默认优先启动 PowerShell 7（`pwsh.exe`，兼容 `WindowsApps` 重解析点），同时支持 Windows PowerShell / CMD / WSL；
   - 输出管道缓冲 256 KB、输入管道 64 KB，配合 `DirectByteBuffer`（128 KB）实现读流零拷贝；
   - 绑定 Win32 Job Object（`JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE`），并严格按防死锁顺序关闭伪控制台，保证子进程树 100% 释放。
2. **终端协议与状态机内核（`libghostty-vt 1.0.2`）**：
   - 通过纯 JNI（`ghostty_jni.c`）直接链接官方 Zig 原生库 `ghostty-vt.dll`，**零 JNA 依赖、热路径零 `malloc`/`free`、零 `*Critical` GC 阻塞**；
   - 支持完整 VT500 / XTerm / 现代 TUI 协议：UTF-8 增量解码、SGR 16/256/24-bit TrueColor、粗/斜/淡色/下划线/波浪下划线/删除线、Unicode Grapheme 分簇与宽字符对齐、10,000 行页式 Scrollback、主/备用屏（`DEC 1049`）、同步输出（`DEC 2026` 帧暂缓防闪烁）、括号粘贴（`DEC 2004`）、鼠标上报（`SGR 1006` / `1000` / `1002` / `1003`）、`DSR` / `DA1` 应答、`OSC 0/2` 标题更新、Resize Reflow。
3. **Skia GPU 原生自绘渲染**：
   - 绕过 Compose `Text` 布局树，使用单 `Canvas` 直调 Skia + Windows DirectWrite 亚像素抗锯齿（`SUBPIXEL_ANTI_ALIAS` + `SLIGHT` Hinting）；
   - 物理像素 DPI 网格对齐（`cellWidth` / `cellHeight` / `baseline`），消除高分屏 1px 白缝与文字发虚；
   - 固定容量 256 行 LRU `RowRenderCache`（`TextBlob` 预烘焙 + 64-bit 全局单调 `rowVersion`）+ 合并同色背景块 + `withFrameNanos` VSync 节流；
   - `VectorGlyphs` 矢量手绘 Box Drawing / Block Elements / Powerline，确保 TUI 边框与方块像素画零缝隙。
4. **桌面交互与外观配置**：
   - **多标签与搜索**：多标签管理（`Ctrl+Shift+T / W`、`Ctrl+Tab`）、右侧可拖拽 Scrollback 滚动条、视口搜索高亮与跳转（`Ctrl+Shift+F`）；
   - **剪贴板与链接**：智能 `Ctrl+C`（有选区复制、无选区发 `SIGINT`）、智能 `Ctrl+V`（有文本走 Bracketed Paste、剪贴板为图片时放行 `0x16` 给 Claude Code 等 TUI 读图）、智能右键（有选区复制、无选区粘贴；鼠标上报模式下 `Shift+左键拖拽` 选区、`Shift+右键` 复制/粘贴）、`Ctrl+鼠标左键` 打开 URL（支持跨行折行长链接、`www.` 自动补全、悬停手型光标、`rundll32` 兜底）；
   - **文件拖拽**：拖拽单个或多个文件/文件夹至终端窗口自动输入绝对路径（含空格/Shell 敏感字符自动双引号转义）；
   - **中文 IME**：AWT 窗口级输入 + `TextInputService` 桥接，候选框光标实时跟随 + 行内虚线 Preedit；
   - **外观设置与持久化**：内置 3 套配色主题 + 8 种背景色预设 + 自定义 `#RRGGBB`、动态全量扫描本机等宽字体（含 `Maple Mono NL NF CN` 等）+ 自定义字体名、字号调节（`10~28px` / `Ctrl + / - / 0`），自动持久化至 `~/.winterm-compose/settings.properties`。

## Verified Acceptance Results (v1.0.0)
| 指标 | 目标 | 实测结果 |
| :--- | :--- | :--- |
| `libghostty-vt` 30 MB 彩色流端到端吞吐（零拷贝 JNI） | ≥ 100 MB/s | **`442.4 MB/s`**（`0.068 s`） |
| 50×150 全屏 7,500 格全脏单次 JNI 导出 | P95 < 2.0 ms | **`P50 = 0.152 ms` / `P95 = 0.249 ms`** |
| 实机 3D 真彩色半块终端压测（`180×86px`，`pelican_bike_3d`） | 远超 `xterm.js` | **`431.6 FPS / 66.3 MB/s`**（对比 Windows Terminal `67.2 MB/s`、`xterm.js` `35.3 MB/s`） |
| 真实 AI CLI 兼容性 | 流畅无残影 | `Claude Code`（备用屏 + 菜单 + `Ctrl+V` 贴图/文本）、`agy` CLI（行内 TUI）均实机验证通过 |
| Release 打包 | 独立 `.exe` | ProGuard 7.6.1 + JDK 21 分代 ZGC + `createReleaseDistributable` 全绿通过 |

## Non-Goals (Current PoC Scope)
- 暂不实现 macOS / Linux PTY（聚焦 Windows 11 ConPTY；因 `libghostty-vt` 与 Skia 渲染层本身跨平台，未来扩展只需替换 `PtyConnector` 实现）。
- 暂不实现多窗格分屏（Split Panes）、`OSC 52` 写入剪贴板、Windows `.msi` 安装包与右键菜单集成（列为后续宿主项目按需扩展项）。
