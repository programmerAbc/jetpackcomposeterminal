# Plans & Milestones

详细计划见 [terminal_dev_plan.md](terminal_dev_plan.md)。

- [x] **Phase 0**: 工程初始化与基准验证（已完成）
  - [x] 环境检查（JDK 21.0.10+7、Gradle 8.14.3）
  - [x] 修订开发计划与初始化项目文档
  - [x] 搭建 Gradle Kotlin DSL + Version Catalog + Compose Desktop 骨架
  - [x] 验证 `.\gradlew.bat test` 与编译链路畅通
- [x] **Phase 1**: 核心 MVP 闭环（已完成并实机验收，已跑通 PowerShell 与 Claude Code）
  - [x] 核心数据模型与环形缓冲（SoA 数组布局 + 稀疏 Grapheme 侧表 + Pending Wrap + 10,000 行环形 Scrollback）
  - [x] Paul Williams VT500 状态机 + 增量 UTF-8 解码 + `TerminalEmulator`
  - [x] Windows ConPTY + Job Object JNA 后端与进程退出防死锁关闭
  - [x] Skia 渲染引擎（DPI 对齐 + 256 行 LRU `RowRenderCache` + `TextBlob`）与窗口级 AWT 键鼠交互
- [x] **Phase 2**: 专业级视觉与完整 TUI 支持（已完成并实机验收中文 IME 跟随）
  - [x] 中文 IME 候选框光标跟随 + 内联虚线下划线 Preedit 绘制
  - [x] 完整 TUI 协议：备用屏（`DEC 1049/1047/47`）、同步输出（`DEC 2026`）、括号粘贴（`DEC 2004`）、鼠标上报（SGR 1006 / 1000 / 1002 / 1003）、OSC 8/52
  - [x] 矢量手绘图形（`VectorGlyphs`：Box Drawing / Block Elements / Powerline）与 Nerd Font 优先字体链
  - [x] 窗口水平缩放 Reflow 软换行重排 + 双击选词 + 备用屏滚轮自动映射方向键
- [x] **Phase 3**: 桌面产品化与打包发布（已完成）
  - [x] 多标签页与会话管理（`Ctrl+Shift+T / W`、`Ctrl+Tab` / `Ctrl+Shift+Tab`、PowerShell / CMD / WSL 一键新建）
  - [x] 内置主题（One Dark / Tokyo Night / Catppuccin）与实时字号缩放（`Ctrl + / - / 0`）
  - [x] Scrollback 历史搜索（`Ctrl+Shift+F` 高亮与上下跳转）+ `Ctrl+Click` 打开 URL
  - [x] 50 MB 彩色日志 VT500 纯解析压测（实测 **555.7 MB/s**，远超 ≥ 100 MB/s 指标）
  - [x] ProGuard 7.6.1 Release 字节码裁剪 + JDK 21 分代 ZGC + `createReleaseDistributable` 独立 Windows `.exe` 打包验证通过
