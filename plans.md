# Plans & Milestones

本项目作为 Windows 11 高性能终端的技术验证（PoC）与可复用组件原型，已完整走完从原型搭建到 `v1.0.0` 定版的全部阶段。详细初始开发规划见 [terminal_dev_plan.md](terminal_dev_plan.md)。

## Completed Milestones

- [x] **Phase 0**: 工程初始化与基准验证
  - [x] 环境检查（JDK 21.0.10+7、Gradle 8.14.3、Compose Multiplatform 1.12.0）
  - [x] 搭建 Gradle Kotlin DSL + Version Catalog + Compose Desktop 骨架
  - [x] 初始化 5 份项目知识文档并验证编译/测试链路
- [x] **Phase 1**: 核心 MVP 闭环
  - [x] 核心数据模型与环形缓冲（SoA 数组布局 + 稀疏 Grapheme 侧表 + 10,000 行 Scrollback）
  - [x] VT500 状态机与 ConPTY + Job Object 后端（防死锁关闭、防止输出泄漏到父控制台）
  - [x] Skia 原生渲染引擎（DPI 物理像素对齐 + 256 行 LRU `RowRenderCache` + `TextBlob`）与窗口级 AWT 键鼠交互
- [x] **Phase 2**: 专业级视觉与完整 TUI 支持
  - [x] 中文 IME 候选框光标跟随 + 内联虚线下划线 Preedit 绘制
  - [x] 完整 TUI 协议：备用屏（`DEC 1049`）、同步输出（`DEC 2026`）、括号粘贴（`DEC 2004`）、鼠标上报（`SGR 1006` / `1000` / `1002` / `1003`）、Reflow 软换行
  - [x] 矢量手绘图形（`VectorGlyphs`：Box Drawing / Block Elements / Powerline）
- [x] **Phase 3**: 桌面产品化与打包发布
  - [x] 多标签页与会话管理（PowerShell / CMD / WSL）、内置主题、实时字号缩放、历史搜索高亮、右侧可拖拽滚动条
  - [x] ProGuard 7.6.1 字节码优化 + JDK 21 分代 ZGC + `createReleaseDistributable` 独立 Windows `.exe`
- [x] **Phase 4**: 内核升级与极限性能调优（追平原生 C++ 终端）
  - [x] 全面接入官方 `libghostty-vt 1.0.2`（Zig 原生 DLL）替代手搓 VT 解析器
  - [x] 全面从 JNA 迁移为纯 JNI（`winterm_native.dll`），100% 移除 JNA 依赖
  - [x] 消除全部 JNI 热路径隐式 `malloc`/`memcpy`/`free`（用 `DirectByteBuffer` + `GetDirectBufferAddress` 替换 6 组 `Get*ArrayElements`），30 MB 吞吐达 **`442.4 MB/s`**，7,500 格全脏单次导出 **`P50 = 0.152 ms`**
  - [x] 接入微软官方稳定版 `Microsoft.Windows.Console.ConPTY 1.25.261109001`（`conpty.dll` + `OpenConsole.exe`）+ 256 KB 管道缓冲，彻底砸穿旧版 `conhost.exe` 42 MB/s 上限
  - [x] 编写纯 C 3D 鹈鹕骑单车 24-bit TrueColor 压测程序（`tools/pelican_bike_3d.c`），实机跑出 **`431.6 FPS / 66.3 MB/s`**（追平 Windows Terminal `67.2 MB/s` 的 98.7%）
- [x] **Phase 5**: 日常主力可用性打磨与 `v1.0.0` 定版
  - [x] `DEC 2026` 同步输出帧暂缓（80 ms 超时兜底）+ 空行/短行尾格零填充 + `OpenConsole` Ink `eraseLines` 集成测试
  - [x] 默认优先启动 PowerShell 7（`pwsh.exe`，兼容 `WindowsApps` 重解析点）
  - [x] 智能 `Ctrl+C` / `Ctrl+V`（含剪贴板图片透传 `0x16` 给 Claude Code）+ 智能右键复制/粘贴
  - [x] 增强 `Ctrl+鼠标左键` 打开链接（跨行折行 URL 拼接、`www.` 补全、手型光标、`rundll32` 兜底）
  - [x] 拖拽文件/文件夹至窗口自动输入绝对路径（自动处理空格与 Shell 敏感字符）
  - [x] 外观设置面板（`⚙` / `Ctrl+,`）：背景色预设与 `#RRGGBB` 自定义、动态全量扫描本机等宽字体（含 `Maple Mono NL NF CN`）、字号调节与 `~/.winterm-compose/settings.properties` 持久化
  - [x] 初始化 Git 仓库（`main`）并定版提交、打标 `v1.0.0`

## Deferred / Future Host Project Backlog（供后续项目按需抽取扩展）
- [ ] **模块化抽离**：将 `nativebridge` + `pty` + `core.ghostty` + `render` + `input` + `TerminalSession/TerminalView` 拆为独立 Gradle 子模块（如 `:winterm-embed`），供宿主项目直接依赖。
- [ ] **可选增强功能**：多窗格分屏（Split Panes）、`OSC 52` 写入系统剪贴板、自定义快捷键映射、Windows `.msi` 安装包与资源管理器右键菜单集成。
- [ ] **跨平台扩展（如需）**：保留 `libghostty-vt` 与 Skia 渲染层不变，新增 `PosixPtyProcess`（macOS / Linux）实现 `PtyConnector` 接口。
