# WinTerm Compose — Product Specification

## Overview
Windows 11 高性能终端模拟器（`winterm-compose`），基于 Compose Multiplatform Desktop + Windows ConPTY + Skia 原生自绘。

## Core Requirements
1. **ConPTY 后端**：通过纯 Kotlin + JNA 对接 Windows ConPTY，支持拉起 `powershell.exe` / `pwsh.exe` / `cmd.exe` / WSL，支持动态 `ResizePseudoConsole`，通过 Win32 Job Object（`JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE`）保证进程树 100% 释放。
2. **VT500 协议与缓冲**：零正则字节流状态机（支持 UTF-8 跨分片解码），支持 SGR 16/256/TrueColor/样式、光标控制、Pending Wrap、滚动区（`DECSTBM`）、`DECTCEM`、`DECCKM`、`DSR` (`CSI 6 n`) / `DA1` (`CSI c`) 应答、10,000 行环形 Scrollback，以及 Phase 2 的备用屏（`DEC 1049`）、同步输出（`DEC 2026`）、括号粘贴（`DEC 2004`）、鼠标上报（SGR 1006）、OSC 8/52 与 Reflow。
3. **Skia 原生渲染**：绕过 Compose `Text` 布局树，使用单 `Canvas` 直调 Skia，采用物理像素 DPI 对齐、合并背景色块、固定容量 LRU `RowRenderCache`（`TextBlob`）与 `withFrameNanos` VSync 节流；Phase 2 增加矢量 Box Drawing / Block Elements / Powerline 与 Nerd Font 右侧借格。
4. **输入与桌面交互**：键盘 VT 编码、鼠标选区/滚轮、`Ctrl+Shift+C/V`、**右键快捷粘贴**（TUI 鼠标上报模式下支持 `Shift+右键` 强制粘贴）、**拖拽文件/文件夹自动输入绝对路径**（含空格/特殊字符自动双引号转义）、**外观设置与持久化**（背景色预设/自定义 `#RRGGBB`、本机等宽字体选择/自定义、字号调节，自动持久化至 `~/.winterm-compose/settings.properties`）、中文 IME 候选框跟随、多标签页/主题/历史搜索/打包分发。

## Non-Goals
- 不支持 macOS / Linux PTY（聚焦 Windows 11 ConPTY）。
- 不引入 C/C++ JNI 编译链。

## Acceptance Targets
- 单帧渲染耗时 P95 < 2 ms（50 × 150）。
- VT 状态机纯解析吞吐 ≥ 100 MB/s；大日志 30 MB/s 下 `Ctrl+C` < 50 ms。
- 稳态内存 150 ~ 250 MB（10,000 行 Scrollback，无持续增长）。
- 冷启动：窗口首帧 < 1.0 s；空配置 Shell（`pwsh -NoProfile` / `cmd`）首行提示符 < 1.5 s。
