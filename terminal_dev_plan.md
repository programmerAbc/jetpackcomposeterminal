# Windows 11 高性能终端模拟器开发计划（Compose Multiplatform）

## 1. 项目概述

基于 **Compose Multiplatform Desktop + Windows ConPTY + Skia 原生自绘**，从零构建一款高性能、低延迟、视觉达一线水准的 Windows 11 终端模拟器（项目暂定名：`winterm-compose`）。

- **项目路径**：`e:\develop\workspace\jetpackcomposeterminal`（当前工作区）
- **核心设计原则**：
  - 彻底绕过 Compose `Text` 布局树，使用单 `Canvas` 直调底层 Skia (`nativeCanvas`) 渲染；
  - 纯 Kotlin + JNA 对接 Windows ConPTY，零 C/C++ 编译链依赖；
  - 协议解析与 UI 彻底解耦，确保核心状态机可 100% 单元测试验证。

---

## 2. 技术选型

| 模块 / 层次 | 选型方案 | 版本 / 路径 | 选型理由 |
| :--- | :--- | :--- | :--- |
| **JDK 运行时** | Microsoft Build of OpenJDK 21 | `D:\develop\jdk\microsoft-jdk-21.0.10-windows-x64\jdk-21.0.10+7` | 本机已安装 LTS 版本，与 Gradle 8.14.3、Kotlin 2.2.x 及 Compose 1.12 完美兼容 |
| **开发语言** | Kotlin | `2.2.20`（K2 编译器） | 高效类型系统、值类（`value class` 打包 Cell 颜色/属性减少堆分配）、协程支持 |
| **UI 框架** | Compose Multiplatform Desktop | `1.12.0` | 官方 Stable 桌面方案，原生多窗口、热重载、内置 Skiko/Skia 渲染引擎 |
| **构建工具** | Gradle (Kotlin DSL) + Version Catalog | Gradle `8.14.3` + `gradle/libs.versions.toml` | 依赖集中管理，内置 `packageMsi` / `packageExe` 桌面打包（需本机 WiX Toolset） |
| **终端底层渲染** | Skiko / Skia (`org.jetbrains.skia.Canvas`) | 随 Compose 1.12 内置（Skia M150） | 自带 GPU Glyph Atlas 字形图集、`TextBlob` 批处理、矢量 `Path` 绘制与 COLR 彩色 Emoji |
| **Windows PTY 接入** | **JNA** (`jna` + `jna-platform`) | `5.15.0+` | 纯 Kotlin 声明 Win32 ConPTY API（`CreatePseudoConsole` 等），无需配置 MSVC/CMake 编译 JNI DLL |
| **异步与并发** | Kotlin Coroutines + 独立 IO 读线程 | `kotlinx-coroutines-core` | 后台阻塞读管道、无锁/轻量锁快照交换、UI 侧按 `withFrameNanos` 合并刷新 |
| **测试与基准** | JUnit 5 + `kotlin-test` | JUnit `5.11+` | 对 VT500 状态机、ANSI/OSC 序列、网格行操作、宽字符计算做全覆盖单测 |

---

## 3. 系统架构设计

```mermaid
flowchart LR
    subgraph OS["Windows 11 内核 / Shell"]
        Shell["PowerShell / cmd / WSL"]
        ConPTY["Windows ConPTY (Pseudo Console)"]
        Shell <--> ConPTY
    end

    subgraph Backend["pty + core 模块 (纯 Kotlin, 无 UI 依赖)"]
        Reader["PTY 后台读线程"]
        Parser["VT500 状态机解析器"]
        Buffer["TerminalBuffer (网格 + 环形 Scrollback + 脏行版本)"]
        Writer["PTY 写线程 / 输入编码器"]
        ConPTY -->|输出管道| Reader
        Reader --> Parser
        Parser --> Buffer
        Writer -->|输入管道| ConPTY
    end

    subgraph Frontend["render + input + ui 模块 (Compose Desktop + Skia)"]
        VSync["withFrameNanos VSync 节流"]
        Cache["RowRenderCache (行级 TextBlob 缓存)"]
        Skia["Skia Canvas 直绘 (TextBlob + 矢量制表符/Powerline + 光标/选区)"]
        Input["键盘/鼠标/IME (AWT InputMethodRequests)"]
        Buffer -->|不可变/带锁行快照| VSync
        VSync --> Cache
        Cache --> Skia
        Input --> Writer
    end
```

### 模块目录规划

```text
winterm-compose/
├── gradle/libs.versions.toml
├── build.gradle.kts
├── settings.gradle.kts
└── src/
    ├── main/kotlin/com/winterm/
    │   ├── pty/                 # Win32 ConPTY JNA 绑定、进程与管道生命周期
    │   │   ├── Win32ConPty.kt
    │   │   ├── ConPtyProcess.kt
    │   │   └── PtyConnector.kt
    │   ├── core/                # 纯逻辑层（与 UI/OS 解耦，便于单元测试）
    │   │   ├── vt/              # Paul Williams VT500 状态机、CSI/OSC/ESC 分发
    │   │   ├── model/           # Cell(紧凑位打包)、TextStyle、Color(16/256/RGB)、Cursor
    │   │   ├── buffer/          # 主屏/备用屏、Scrollback 环形队列、脏行版本追踪、Reflow
    │   │   └── unicode/         # East Asian Width (wcwidth)、宽字符与 Emoji 占位判定
    │   ├── render/              # Skia 高性能自绘引擎
    │   │   ├── FontManager.kt   # 主字体 + 回退字体链 (Nerd Font / 中文 / Emoji) + 缓存
    │   │   ├── VectorGlyphs.kt  # Box Drawing / Block Elements / Powerline 矢量手绘
    │   │   ├── RowRenderCache.kt# 行级 TextBlob 与合并背景色块缓存
    │   │   └── TerminalRenderer.kt
    │   ├── input/               # 键鼠与输入法处理
    │   │   ├── KeyEncoder.kt    # 键盘事件 → VT/XTerm 控制序列
    │   │   ├── SelectionManager.kt # 鼠标拖拽选区、双击选词、三击选行、复制粘贴
    │   │   └── ImeHandler.kt    # AWT InputMethodRequests 接入，中文候选框光标跟随
    │   └── ui/                  # Compose 桌面壳层
    │       ├── TerminalView.kt  # 单 Canvas Composable 宿主
    │       ├── Theme.kt         # 配色主题（One Dark / Tokyo Night / Catppuccin）
    │       └── MainWindow.kt    # 窗口、多标签页、快捷键、标题栏
    └── test/kotlin/com/winterm/
        ├── core/vt/             # VT 状态机、SGR 色彩/反色、光标/滚动区单测
        ├── core/buffer/         # 环形缓冲、备用屏切换、宽字符覆盖边界单测
        └── benchmark/           # 大吞吐解析性能测试
```

---

## 4. 量化技术指标

### 4.1 性能指标

| 指标项 | 目标值 | 测试方法 |
| :--- | :--- | :--- |
| **常规单帧渲染耗时** | **< 2 ms**（全屏 50 行 × 150 列） | 记录 `TerminalRenderer.render()` 耗时 P95 |
| **高刷满帧流畅度** | 稳定 **60 / 120 / 144 fps**（跟随显示器刷新率） | 快速滚动 10,000 行历史日志 / `btop` 刷新 |
| **大日志吞吐能力** | 后台持续输出 **≥ 30 MB/s** 时 UI 不卡死，按下 `Ctrl+C` 响应 **< 50 ms** | 运行高频打印脚本（如连续输出 100 万行彩色文本） |
| **VT 状态机解析速度** | 纯解析吞吐 **≥ 100 MB/s**（零正则、零高频临时对象分配） | JUnit 基准测试喂入 50 MB 含 ANSI 颜色字节流 |
| **内存占用（稳态）** | 单标签 10,000 行 Scrollback 稳定在 **150 ~ 250 MB**，无持续增长 | 连续跑 100 万行日志后观察 JVM 堆内存与 GC 回收 |
| **冷启动到首屏就绪** | **窗口首帧 < 1.0 s**；空配置 Shell（`pwsh -NoProfile` / `cmd`）首行提示符 **< 1.5 s** | 分别记录进程启动到窗口首帧渲染、以及 ConPTY 首行提示符完成计时 |

### 4.2 协议与视觉兼容性指标

| 维度 | 达标标准 |
| :--- | :--- |
| **色彩体系** | 完整支持 16 色主题、256 索引色、24-bit 真彩色（TrueColor）、反色（SGR 7）、暗淡（Dim）、粗体/斜体/下划线/删除线/彩色波浪线 |
| **TUI 兼容** | 正常显示并交互 `PowerShell`、`cmd`、`git`、`vim/neovim`、`btop`、Claude Code 等现代 CLI/TUI |
| **字符图标与排版** | Box Drawing / Block Elements / Powerline 100% 矢量严丝合缝零断线；Nerd Font 自动回退且支持右侧借格不截断；中文全角双宽对齐不漂移；彩色 Emoji 正常显示 |
| **输入体验** | Windows 中文输入法（微软拼音/搜狗等）候选框精准跟随光标；支持 `Ctrl+Shift+C/V`、鼠标拖拽选区、双击选词、滚轮翻页 |
| **资源安全** | 关闭标签页或窗口时，ConPTY 句柄、子进程树、管道句柄 100% 释放，无僵尸进程残留 |

---

## 5. 分阶段实施步骤

### Phase 0：工程初始化与基准验证
**目标**：搭好可构建、可运行的最小 Compose Desktop 工程。
1. 在目标目录创建 Gradle Kotlin DSL 项目，配置 `libs.versions.toml`（Kotlin 2.2.x、Compose Multiplatform 1.12.0、JNA、JUnit 5），指定使用 `D:\develop\jdk\microsoft-jdk-21.0.10-windows-x64`。
2. 搭建上述分包骨架与基础窗口 `MainWindow.kt`。
3. 验证 `./gradlew run` 可正常弹出 Compose Desktop 窗口，`./gradlew test` 可正常运行。

> **里程碑验收**：窗口秒开，Gradle 编译与单测链路完全畅通。

---

### Phase 1：核心 MVP 闭环（可运行、可日常敲命令）
**目标**：跑通“输入 → ConPTY → VT 解析 → 网格 → Skia 渲染”全链路。
1. **ConPTY 后端 (`pty/`)**：
   - 使用 JNA 绑定 `CreatePipe`、`CreatePseudoConsole`、`ResizePseudoConsole`、`ClosePseudoConsole`、`InitializeProcThreadAttributeList`、`UpdateProcThreadAttribute`（注意 64 位下 `PSEUDOCONSOLE` 属性 `lpValue` 传 `HPCON` 句柄值本身而非指针）、`CreateProcessW`、`ReadFile`、`WriteFile`，以及 **Win32 Job Object**（`CreateJobObjectW` / `SetInformationJobObject` / `AssignProcessToJobObject`，开启 `JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE` 确保进程树 100% 清理）。
   - 实现 `ConPtyProcess`：拉起 `powershell.exe` / `pwsh.exe`，启动独立后台读取线程，关闭时保持读线程排空管道直到 EOF 再回收资源，避免 `ClosePseudoConsole` 死锁。
2. **核心数据模型与缓冲 (`core/model/`, `core/buffer/`)**：
   - 用紧凑结构体（`Int` / `Long` 位压缩属性 + 字符码点）实现 `TerminalCell` 与 `TerminalRow`（含 `version` 脏标记与稀疏 **Grapheme 侧表**以兼容多码点 Emoji/组合字符）。
   - 实现 `TerminalBuffer`：屏幕网格、光标位置与 **延迟换行（Pending Wrap / Xenl）**、基本滚动区（Scroll Region `DECSTBM`）、10,000 行环形 Scrollback Buffer。
3. **VT500 状态机 (`core/vt/`)**：
   - 严格按 Paul Williams VT500 状态表实现零正则字节流状态机（支持 UTF-8 跨分片解码）。
   - 实现核心控制码：CR/LF/BS/TAB、CSI 光标移动（CUU/CUD/CUF/CUB/CUP）、清屏/清行（ED/EL）、插入/删除行列字符（IL/DL/ICH/DCH/ECH）、滚屏（SU/SD）、光标显隐（`DECTCEM` `CSI ? 25 h/l`）、应用光标键模式（`DECCKM` `CSI ? 1 h/l`）、**设备状态查询应答（`DSR` `CSI 6 n` / `DA1` `CSI c`）**、SGR 全套色彩（16/256/RGB/反色/粗体/斜体/下划线/Dim）、OSC 0/2 窗口标题。
4. **Skia 基础渲染器 (`render/`)**：
   - 实现 `FontManager`（主字体度量 `cellWidth`/`cellHeight` 物理像素 DPI 对齐 + 基础回退字体缓存）。
   - 实现 `RowRenderCache`（仅缓存视口附近行的固定容量 LRU，避免 10,000 行全量驻留 Skia 堆外内存）+ `TerminalRenderer`：合并背景矩形 + Skia `TextBlob` 精确按 `col * cellWidth` 绘制 + 光标渲染 + `withFrameNanos` VSync 节流。
5. **基础交互 (`input/`, `ui/`)**：
   - 键盘输入编码（普通字符、回车、退格、方向键、Home/End/PgUp/PgDn、Ctrl+A~Z、Function 键）。
   - 窗口尺寸变化自动计算新 `cols × rows` 并调用 `ResizePseudoConsole`。
   - 鼠标拖拽选区、滚轮翻看 Scrollback、`Ctrl+Shift+C / V` 复制粘贴。
6. **单元测试**：覆盖 UTF-8 拆包、VT 状态机跳转、SGR 真彩色与反色、光标边界与滚动区。

> **里程碑验收**：直接运行程序，在 PowerShell 中敲 `dir`、`git status`、`ping`、运行 24-bit 真彩色测试脚本，确认显示无乱码、滚屏丝滑、复制粘贴与 `Ctrl+C` 中断正常。

---

### Phase 2：专业级视觉与完整 TUI 支持
**目标**：达到专业现代终端的视觉精度与 TUI 兼容性。
1. **完整 TUI 协议补强**：
   - Alternate Screen 备用屏切换（`DEC 1049`）与主/备光标状态保存恢复；
   - 括号粘贴模式（Bracketed Paste `DEC 2004`）、同步输出（Synchronized Output `DEC 2026`，防 TUI 闪烁）、鼠标上报模式（SGR 1006 / 1000 / 1002）；
   - OSC 8 超链接、OSC 52 剪贴板写入。
2. **矢量手绘图形 (`render/VectorGlyphs.kt`)**：
   - 拦截 `Box Drawing (U+2500–U+257F)`、`Block Elements (U+2580–U+259F)`、`Powerline (U+E0B0–U+E0B3)`，直接通过 Skia `drawRect` / `drawPath` 贴合像素边界绘制，彻底消除断线与白缝。
3. **Unicode 宽字符、Nerd Font 与 Emoji**：
   - 完善 `wcwidth` 宽字符表（CJK 全角占 2 格，处理覆盖半个宽字符时的清理逻辑）；
   - 实现回退字体链（主字体 → Nerd Font → 中文字体 → Segoe UI Emoji）及 **Nerd Font 右侧借格（Overflow）** 渲染逻辑。
4. **中文输入法（IME）跟随 (`input/ImeHandler.kt`)**：
   - 对接 AWT `InputMethodRequests`，实时向 Windows 上报光标屏幕像素矩形，实现中文候选框精准跟随 + 预编辑文本（Preedit）内联绘制。
5. **窗口缩放重排（Reflow）**：
   - 标记软换行（Wrapped Line），在水平缩放窗口时自动重新折行并同步修正光标位置。

> **里程碑验收**：在终端内流畅运行 `vim`/`neovim`、`btop`、带 `Oh My Posh` / `Starship` 的 PowerShell 提示符、以及中文输入法打字，确认边框严丝合缝、Nerd Font 图标不被截断、IME 候选框精准贴近光标。

---

### Phase 3：桌面产品化与打包发布
**目标**：具备日常主力终端的完整桌面功能。
1. **多标签页与会话管理**：支持新建/关闭/切换标签页（`Ctrl+Shift+T / W / Tab`），每个标签独立 ConPTY 实例，支持默认 Shell 切换（PowerShell / cmd / WSL）。
2. **配色主题与外观设置**：内置经典主题（One Dark / Tokyo Night / Catppuccin），支持字号缩放（`Ctrl + / - / 0`）、行高微调、背景透明度。
3. **历史搜索与超链接交互**：`Ctrl+Shift+F` 在 Scrollback 中高亮搜索，`Ctrl+Click` 打开终端中的 URL。
4. **性能压测与原生分发打包**：
   - 执行 50 MB 大日志吞吐压测与内存泄露检查；
   - 配置 Gradle `packageMsi` / `packageExe`，输出可独立运行的 Windows 安装包。

> **里程碑验收**：通过全部性能指标验收，成功打包出独立 `.exe`/`.msi` 安装包并验证冷启动与句柄清理。

---

## 6. 核心风险与应对策略

| 风险点 | 具体表现 | 应对方案 |
| :--- | :--- | :--- |
| **ConPTY 进程/句柄泄露与关闭死锁** | 关闭窗口后子进程树残留，或 `ClosePseudoConsole` 阻塞死锁 | 绑定 Win32 Job Object（`JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE`）确保进程树回收；关闭时保持输出管道读线程持续排空直到 EOF，按序释放 `HPCON`、管道与进程句柄，并挂 JVM ShutdownHook 兜底 |
| **高频刷屏导致 UI 卡死或 OOM** | 后台每秒输出几十 MB，UI 重绘跟不上或 Skia 堆外内存增长 | 读线程与渲染线程完全解耦，采用 VSync 节流合并帧；Scrollback 使用固定容量环形数组复用行对象；`RowRenderCache` 采用视口窗口/LRU 上限控制 |
| **中文/Emoji 宽度不一致导致光标错位** | 输入或删除中文/组合 Emoji 时字符重叠或错列 | 统一由 `UnicodeWidth` 判定占位（1 或 2），维护主格（Lead Cell）与延续格（Continuation Cell）配对，多码点 Grapheme 走稀疏侧表存储 |
| **Compose 焦点与 AWT IME 冲突** | 切到纯 Canvas 后无法唤起中文输入法或与 `SkiaLayer` 冲突 | 优先通过 Compose `PlatformTextInputModifierNode` / 桌面端 TextInput 扩展点接入，先做最小 IME 跟随原型验证后再集成 |
