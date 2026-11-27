# WinTerm Compose

一个基于 **Jetpack Compose Multiplatform Desktop + Skia GPU + 官方 `libghostty-vt` (Zig) + 微软官方 `OpenConsole` ConPTY + 纯 JNI 零拷贝桥接** 的 Windows 11 高性能终端模拟器（技术验证与可复用组件原型）。

> **核心结论**：通过 `OpenConsole.exe` + `DirectByteBuffer` 零拷贝 JNI + `libghostty-vt 1.0.2` + Skia DirectWrite 亚像素渲染 + JDK 21 分代 ZGC，Kotlin / JVM 桌面终端在实机 24-bit TrueColor 3D 压测下跑出 **`431.6 FPS / 66.3 MB/s`**，性能追平微软纯 C++ **Windows Terminal（`67.2 MB/s`）的 98.7%**，大幅超越 Electron / `xterm.js`（`35.3 MB/s`）。

---

## 核心实测性能指标

| 测试项 | 实测数据 | 对比参考 |
| :--- | :--- | :--- |
| **`libghostty-vt 1.0.2` 端到端解析吞吐**（30 MB 彩色流，零拷贝 JNI） | **`442.4 MB/s`**（`0.068 s`） | 较纯 Kotlin 解析快 ~7×，较 `xterm.js` 快 15~30× |
| **50×150 全屏 7,500 格全脏单次批量导出** | **`P50 = 0.152 ms` / `P95 = 0.249 ms`** | 单帧仅 1 次 JNI 调用，较 JNA 逐格调用提速 ~20× |
| **实机 24-bit TrueColor 3D 终端压测**（`180×86px`，`tools/pelican_bike_3d.c`） | **`431.6 FPS` / `2.4 ms` / `66.3 MB/s`** | Windows Terminal `67.2 MB/s`（**98.7%**）；`xterm.js` `35.3 MB/s` |
| **热路径 JNI 堆分配 / GC 阻塞** | **0 `malloc`、0 `Get*ArrayElements`、0 `*Critical`** | 全链路 `DirectByteBuffer` 零拷贝，与 JDK 21 分代 ZGC 零冲突 |
| **Skia 行级渲染缓存** | **固定 256 行 LRU** + **64-bit `AtomicLong` 版本号** | 10,000 行 Scrollback 恒定低内存、无堆外泄漏、无回卷冲突 |

---

## 三层解耦架构

本项目按三层严格解耦，终端引擎与渲染组件可直接抽离嵌入其他 Compose Multiplatform Desktop / JVM 项目：

```text
[1. Windows ConPTY I/O 层]     conpty_jni.c + conpty.dll + OpenConsole.exe (1.25)
  • 绕过系统旧版 conhost.exe 42 MB/s 瓶颈（异常自动回退 kernel32）
  • 256 KB 输出管道 + 128 KB DirectByteBuffer 零拷贝读流 + Win32 Job Object 进程树回收
        │  DirectByteBuffer (零 malloc / 零拷贝)
        ▼
[2. VT 协议与状态机内核层]     ghostty_jni.c + 官方 libghostty-vt 1.0.2 (Zig)
  • 两阶段最小持锁同步 + 6 组预分配 DirectByteBuffer 单次 JNI 批量导出全部脏行
  • 10,000 行页式 Scrollback、主/备屏、DEC 2026、Grapheme 分簇、Resize Reflow
        │  ViewportSnapshot (不可变帧快照)
        ▼
[3. Skia GPU 渲染与交互层]     Compose Multiplatform 1.12.0 + Skia (Skiko 0.150.1)
  • DirectWrite 亚像素抗锯齿 + 物理像素 DPI 对齐 + 256 行 LRU TextBlob + 矢量方块/制表符
  • AWT 窗口级键鼠、中文 IME 光标跟随、文件拖拽、外观持久化
```

---

## 主要技术特性

### 1. 极致字体与图形渲染
- **DirectWrite 原生亚像素抗锯齿**：开启 `FontEdging.SUBPIXEL_ANTI_ALIAS` + `isSubpixel = true` + `FontHinting.SLIGHT`；
- **物理像素 DPI 网格对齐**：`cellWidth`、`cellHeight`、`baseline` 按缩放比精确对齐物理像素整数边界，消除高分屏 1px 白缝与文字发虚；
- **Skia `TextBlob` 预烘焙直推 GPU**：绕过 Compose `Text` 布局树，合并同色背景块；
- **矢量图形手绘（`VectorGlyphs`）**：Box Drawing / Block Elements / Powerline 由 Skia 矢量矩形无缝绘制，彻底消灭字体拼接缝；
- **全量本机等宽字体探测**：自动扫描本机全部等宽编程字体（支持 `Maple Mono NL NF CN`、`Cascadia Mono`、`JetBrains Mono`、`Nerd Font`、`Sarasa`、`Consolas` 等）+ 完整中文 / Emoji 回退链。

### 2. 现代 TUI 与 AI CLI 深度兼容
- 实机验证流畅运行 **`Claude Code`**、**`agy` CLI** 等现代流式 AI Agent TUI；
- 完整支持 **24-bit TrueColor**、粗/斜/淡色/下划线/**波浪下划线**/删除线；
- **`DEC 2026` 同步输出帧暂缓**（80 ms 超时兜底，消除清屏重绘闪烁）；
- **主/备用屏**（`DEC 1049`）、**括号粘贴**（`DEC 2004`）、**鼠标上报**（`SGR 1006` / `1000` / `1002` / `1003`）、**Resize Reflow**（90 ms 防抖同步 ConPTY）、`DSR` / `DA1` / `OSC 0/2` 动态标题；
- **10,000 行 Scrollback** + 右侧可拖拽滚动条 + 视口历史搜索高亮（`Ctrl+Shift+F`）。

### 3. Windows 原生桌面交互
- **Shell 与多标签**：默认优先启动 **PowerShell 7 (`pwsh.exe`)**（兼容 `WindowsApps` 重解析点），支持一键新建 PowerShell / CMD / WSL 多标签页（`Ctrl+Shift+T / W`、`Ctrl+Tab`）；
- **智能剪贴板与选区**（与 Windows Terminal 一致）：
  - 有选区时 `Ctrl+C` 或 **右键** 直接复制并清除选区；
  - 无选区时 `Ctrl+C` 发送 `SIGINT`，`Ctrl+V` 或 **右键** 直接粘贴（剪贴板为图片/截图时，`Ctrl+V` 自动放行 `0x16` 给 Claude Code 等 TUI 贴图）；
  - 鼠标上报模式下按住 `Shift + 左键拖拽` 选区、`Shift + 右键` 复制/粘贴；
- **链接与文件拖拽**：
  - **`Ctrl + 鼠标左键`** 打开链接（支持跨行折行长 URL、`www.` 自动补全、悬停手型光标、`rundll32` 兜底）；
  - **拖拽文件/文件夹**至窗口自动输入绝对路径（含空格或 Shell 特殊字符自动双引号包裹）；
- **中文输入法（IME）**：候选框光标像素级实时跟随 + 行内虚线 Preedit；
- **外观设置面板（`⚙` / `Ctrl+,`）**：3 套内置主题、8 种背景色预设 + 自定义 `#RRGGBB`、本机等宽字体选择/自定义、字号调节（`10~28px` / `Ctrl + / - / 0`），自动持久化至 `~/.winterm-compose/settings.properties`。

---

## 快速构建与运行

### 环境要求
- **OS**：Windows 10 / 11 (x64)
- **JDK**：JDK 21（项目默认开启 `-XX:+UseZGC -XX:+ZGenerational`）
- **C 编译器（仅修改 `native/jni/*.c` 时需要）**：Visual Studio / MSVC x64 BuildTools

### 常用命令
```powershell
# 运行全量单元测试与吞吐/渲染微基准测试
.\gradlew.bat test

# 直接运行桌面端
.\gradlew.bat run

# ProGuard 7.6.1 优化并打包独立 Windows .exe 分发版
.\gradlew.bat createReleaseDistributable
# 产物位置：build\compose\binaries\main-release\app\WinTermCompose\WinTermCompose.exe

# 修改 native/jni/*.c 后重新编译 winterm_native.dll
cmd.exe /c native\jni\build_jni.bat
```

---

## 文档与复用指南

- [docs/spec.md](docs/spec.md) — 产品需求规格与实测验收指标
- [docs/architecture.md](docs/architecture.md) — 三层架构设计、关键决策与 **其他项目嵌入复用指南（第 4 节）**
- [plans.md](plans.md) — 阶段里程碑与后续宿主项目扩展清单
- [lessons.md](lessons.md) — ConPTY / JNI 零拷贝 / Skia / Compose Desktop 实战避坑沉淀
- [handoff.md](handoff.md) — `v1.0.0` 定版交接与验证记录
