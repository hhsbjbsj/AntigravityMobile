<div align="center">

# 🚀 Antigravity 手机伴侣（AntigravityMobile）

**专为最新 Google Antigravity（v2.42+）打造的全栈中文移动端控制中心**

原生 Android 客户端 · 零黑窗 Windows 托盘引擎 · Rust 多屏远程桌面 · Antigrative 全景用量大屏

[![最新版本](https://img.shields.io/github/v/release/hhsbjbsj/AntigravityMobile?label=%E6%9C%80%E6%96%B0%E7%89%88%E6%9C%AC&color=2563eb&style=flat-square)](https://github.com/hhsbjbsj/AntigravityMobile/releases/latest)
[![下载量](https://img.shields.io/github/downloads/hhsbjbsj/AntigravityMobile/total?label=%E6%80%BB%E4%B8%8B%E8%BD%BD&color=16a34a&style=flat-square)](https://github.com/hhsbjbsj/AntigravityMobile/releases/latest)
[![平台支持](https://img.shields.io/badge/%E5%B9%B3%E5%8F%B0-Windows%20%2B%20macOS%20%2B%20Android-6366f1?style=flat-square)](#-30-%E7%A7%92%E5%BF%AB%E9%80%9F%E4%B8%8A%E6%89%8B)
[![开源协议](https://img.shields.io/badge/%E5%8D%8F%E8%AE%AE-MIT-f59e0b?style=flat-square)](LICENSE)

[📥 下载最新版（Windows + Android）](https://github.com/hhsbjbsj/AntigravityMobile/releases/latest) · [⚡ 一行安装命令](#-30-秒快速上手) · [✨ 核心特性](#-核心特性全景) · [🏗️ 系统架构](#️-系统架构) · [❓ 常见问题](#-常见问题排查)

</div>

---

> **项目定位与安全承诺**：本项目由 `hhsbjbsj` 面向最新 **Antigravity v2.42+ App / IDE**（全面兼容 Gemini Neon / Carbon / Hydrogen / Helium / Orchestrator 与 Claude 5.5 系列模型）持续深度重构与独立维护。**坚持单账号、零风控原则**——绝不读取/提取 Google 账号凭证、不提供多账号切号池，所有通信均在你的局域网或 Tailscale 私有加密网络内直连完成。

---

## ⚡ 30 秒快速上手

### 第一步：电脑端一键部署（Windows & macOS 全支持）

**💻 Windows 10 / 11 一行自动安装**（PowerShell 粘贴即可：自动下载便携包 + 依赖 + 桌面托盘快捷方式 + 弹出扫码页）：

```powershell
# 国内镜像加速（推荐）
irm https://ghfast.top/https://raw.githubusercontent.com/hhsbjbsj/AntigravityMobile/main/scripts/install.ps1 | iex

# GitHub 官方源
irm https://raw.githubusercontent.com/hhsbjbsj/AntigravityMobile/main/scripts/install.ps1 | iex
```

**🍎 macOS（Apple Silicon / Intel）一行自动安装**（终端粘贴即可：自动下载原生 macOS 控屏引擎 + 桌面启动图标）：

```bash
# 国内镜像加速（推荐）
curl -fsSL https://ghfast.top/https://raw.githubusercontent.com/hhsbjbsj/AntigravityMobile/main/scripts/install-macos.sh | bash

# GitHub 官方源
curl -fsSL https://raw.githubusercontent.com/hhsbjbsj/AntigravityMobile/main/scripts/install-macos.sh | bash
```

> **手动下载方式**：前往 [**Releases 最新版本页**](https://github.com/hhsbjbsj/AntigravityMobile/releases/latest) 下载对应系统的便携包：
> - **Windows**：解压 `AntigravityMobile-v*-Windows.zip` 后直接双击 **`点我一键启动.bat`**（或 `start-tray.bat` 托盘版 / `start.bat` 控制台版）。
> - **macOS**：解压 `AntigravityMobile-v*-macOS.zip` 后双击 **`点我一键启动-macOS.command`**（首次远程控屏需在「系统设置 → 隐私与安全性」中开启「屏幕录制」与「辅助功能」）。

### 第二步：手机端安装与秒连（Android 10+）

1. 前往 [**Releases 最新版本页**](https://github.com/hhsbjbsj/AntigravityMobile/releases/latest) 下载并安装 `AntigravityMobile-v*-Android.apk`。
2. 打开 App，任选一种连接方式（**零手动输 IP**）：
   - **📡 搜局域网电脑（推荐）**：手机与电脑在同一 Wi-Fi 下，点击自动扫描 UDP 广播秒连。
   - **📷 扫码一键连接**：竖屏离线扫码（无需谷歌框架），扫描电脑托盘页或终端二维码自动并行探测 Tailscale 与局域网地址。
   - **🔗 粘贴链接 / 多主机保存**：复制电脑连接链接直接粘贴，或自动记住家中/公司多台主机，顶部标题栏一键切换。
3. **后续升级**：无需再手动找安装包，在手机端 **「设置 → 检查更新」** 即可自动检测 GitHub 最新 Release（支持国内镜像自动回退）并应用内直接安装。

---

## ✨ 核心特性全景

### 💬 原生结构化对话 & 会话内 Diff 抽屉
- **完整历史聊天记录**：彻底修复旧版翻看历史对话空白或切换丢失问题，原生流畅渲染完整对话流、折叠思考过程、Markdown 代码块与产物（Artifact）全屏预览。
- **行内交互与审批**：直接在手机上点击多选交互按钮、同意/拒绝工具调用、切换历史对话、新建会话、切换目标窗口（`2.0 | IDE`）与模型。
- **会话内工作区 Diff 抽屉**：聊天界面顶部集成实时变更徽章，无需切去 Git 页面即可滑出改动文件列表并查看红绿增删 Diff。

### 📊 Antigrative 全景用量与数据大屏
- **实时配额监控与耗尽预测**：采用三层自动回退读取（官方 CLI → CDP 面板解析 → 语言服务），精准展示 Gemini / Claude 5 小时与每周剩余额度、重置倒计时与消耗速率预测。
- **深度统计分析仪表盘**：直接读取本地历史转录数据，手机端原生 Canvas 呈现：
  - 实时指标条：**TPS 生成速度**、**缓存命中率**、**当前上下文窗口占用**
  - **12 周（84 天）活跃热力图**（GitHub 贡献图风格）
  - **14 天 Token 消耗冰山图**（输入 / 缓存 / 输出分层可视化）
  - **24 小时编码作息分布图**
  - **各模型统一费用拆解与明细排行**

### 🧩 4×2 手机桌面额度与状态小组件
- 长按手机桌面添加 **Antigravity 额度看板（4×2）** 小组件，无需打开 App 即可实时掌握电脑在线状态、智能体空闲/运行/等待输入状态以及 Gemini / Claude 剩余额度，支持点击刷新或一键直达对话。

### 🔔 实时可交互通知 & Android 16 实况胶囊
- **通知栏直接处理任务**：当智能体需要你选择方案或等待补充指令时，推送可交互系统通知——可直接在通知栏**点选预设选项**，或像微信一样通过 **快捷回复** 直接输入文字发回电脑。
- **后台保活与实况胶囊**：内置可选前台保活服务防止系统杀后台；在 Android 16（API 36+）上自动适配系统级 **Live Updates 实况胶囊** 进度展示。

### 🖥️ Rust 多屏全屏远程桌面 & 真实拖拽操控
- **多显示器动态切换**：Rust 引擎基于 DXGI 枚举与 Win32 显示器几何映射，支持双屏/多屏一键切换（如 `屏1·主 | 屏2`），自动适配不同分辨率与副屏坐标偏移。
- **横屏沉浸全屏与折叠 HUD**：支持一键进入横屏全屏操控模式，工具栏可随时收起，视野无遮挡。
- **原生 Win32 真实拖拽**：采用底层 `SendInput` + `MOUSEEVENTF_VIRTUALDESK` 虚拟桌面绝对坐标，结合低延迟 WebSocket 有序指令通道，支持触控/鼠标双模式下的**长按拖拽窗口（带震动反馈）**、**双击拖拽**与**一键拖拽锁定按钮**，辅以双指缩放、三指滚动与粘滞修饰键（`Ctrl / Alt / Shift / Win / Tab / Esc`）。
- **绝不强杀运行中的 Antigravity**：启动助手时自动复用已在运行的 Antigravity 实例，绝不意外关闭你正在进行的任务。

### 📂 工作区文件管理、Git 助手与多主机切换
- **多主机无缝切换**：自动保存连接过的每一台电脑（如家里台式机、公司主力机、笔记本），轻点顶部工作区标题即可随时切换主机与工作区目录。
- **文件浏览与互传**：目录树浏览、代码语法高亮预览、多选打包 ZIP 下载到手机、从手机上传本地文件或图片到电脑工作区。
- **安全 Git 工作台**：查看分支状态、已暂存/未暂存/未跟踪文件、彩色 Diff 预览、暂存/取消暂存/丢弃/本地提交与分支切换（出于安全考量，故意不开放远程 `push`）。
- **剪贴板双向同步 & 网页版备用**：支持手机与电脑剪贴板一键同步；同时保留移动端网页版（`/`）与本机管理后台（`/admin`），浏览器也可随时直连。

---

## 🏗️ 系统架构

```text
┌─────────────────────────────────────────────────────────────────────────┐
│  你的 Windows 电脑（托盘无黑窗模式 / 控制台模式）                           │
│                                                                         │
│  Antigravity (v2.42+) ◄── CDP (9333) ──► Node 桥接服务 (:5000 / UDP 5001) │
│   · 完整对话流 / 审批                       │   ▲                        │
│   · 实时配额 / 本地转录统计                  │   │ 本机 WS (:47632)       │
│                                            │   ▼                        │
│                                            │ desktop-helper.exe (Rust)  │
│                                            │  · DXGI 多屏实时推流         │
│                                            │  · Win32 SendInput 真实拖拽  │
└────────────────────────────────────────────┼────────────────────────────┘
                               局域网 UDP 自动发现 / 扫码 / Tailscale 私有加密网
                                             │
                            📱 原生 Android 客户端（Kotlin + Compose M3）
                              · 对话 + Diff 抽屉 · Antigrative 用量大屏
                              · 多屏全屏远程桌面 · 4×2 桌面小组件 · 实时互动通知
```

### 核心模块一览

| 模块 | 说明 |
|------|------|
| `android/` | 原生 Android 客户端（Kotlin 2.0 + Jetpack Compose Material 3 / Material You 动态取色），详见 [android/README.md](android/README.md) |
| `rust-helper/` | 轻量级 Rust 桌面引擎（`desktop-helper.exe`）：DXGI 多屏采集、JPEG / H.264 编码、Win32 `SendInput` 跨屏键鼠注入与进程守护，详见 [rust-helper/README.md](rust-helper/README.md) |
| `src/http-server.mjs` | Express + WebSocket 单端口服务（`:5000`）、UDP `:5001` 局域网发现广播、低延迟鼠键中继与高清配对页 `/connect` |
| `src/dashboard-analytics.mjs` | Antigrative 本地转录解析引擎（TPS、缓存命中率、12 周热力图、14 天冰山图、24h 作息、模型费用拆解） |
| `src/antigravity-dom.mjs` & `src/cdp-client.mjs` | Antigravity v2.42+ 结构化对话解析、完整历史同步、三层自动回退配额读取 |
| `src/pairing-service.mjs` & `src/git-service.mjs` | 设备配对鉴权、PIN 安全保护与本地 Git 工作区管理 |
| `scripts/tray-launcher.ps1` & `scripts/install.ps1` | Windows 零黑窗系统托盘启动器与 PowerShell 一行自动安装部署脚本 |

---

## 📈 演进里程碑

- **`v1.9.4`**：正式新增 **macOS 全平台适配**（`AntigravityMobile-v*-macOS.zip` 便携包、CoreGraphics Retina 逻辑坐标多屏控屏、macOS 辅助功能/录屏权限引导、原生 `pbcopy/pbpaste` 剪贴板、`~/Library/Application Support` 自动 CDP 发现、双击 `.command` 一键启动与 `curl` 一行安装脚本）。
- **`v1.9.3`**：替换为**纯净原生 Google Antigravity 彩虹图标（纯白底无暗圈）** + 新增根目录 `点我一键启动.bat` + Node 启动自动拉起 `desktop-helper` 兜底引擎。
- **`v1.9.2`**：全面重构对话长文原生 Compose 富文本排版引擎（`RichMessageView`）——精致字号与 1.58× 呼吸行距、清晰段落留白、列表悬挂缩进、行内代码徽章高亮、可一键复制的独立代码块卡片、引用竖条、横向滚动表格与自由划词复制。
- **`v1.9.0–v1.9.1`**：新增**手机端模型切换 + ChatGPT 风格推理强度滑块（低 / 中 / 高 / 超高）** + 键盘零空白修复 + Windows 静态链接 `desktop-helper.exe`（免 VC++ 运行库）与屏幕权限/配对状态诊断提示。
- **`v1.8.1–v1.8.2`**：升级纯 Win32 `SendInput` 鼠标点击/滚轮注入 + Windows 托盘/控制台标准 UAC 管理员提权（解锁米哈游启动器、任务管理器等高权限窗口）+ 真正零黑框托盘子进程 + 修复工作区根目录识别与文件列表越界自动回退。
- **`v1.8.0`**：Windows 零黑窗系统托盘模式 + PowerShell 一行安装脚本 + Android 应用内自动更新 + 多主机一键切换 + 会话内 Diff 抽屉 + 4×2 手机桌面额度小组件。
- **`v1.7.0`**：局域网 UDP `:5001` 零配置自动发现 + 纯 ASCII 终端二维码（彻底修复中文 CMD 错位）+ 紧凑短链扫码与链接粘贴连接。
- **`v1.6.0`**：全套 Antigrative 用量与消耗大屏（热力图 / 冰山图 / 24h 作息 / 费用拆解 / TPS）+ 可交互选项与快捷回复通知 + 后台保活 + Android 16 实况胶囊。
- **`v1.5.x`**：内置离线竖屏扫码连接 + Tailscale / 局域网并行高速探测 + 一键便携包与 CI 自动发布 Release。
- **`v1.4.0`**：原生 Win32 `SendInput` + `MOUSEEVENTF_VIRTUALDESK` 虚拟桌面键鼠引擎 + WebSocket 实时有序转发 + 触控/鼠标双模式长按真实拖拽窗口。
- **`v1.3.0`**：多显示器 DXGI 采集与动态切屏 + 横屏沉浸全屏操控 + 修复 Antigravity v2.42+ 额度读取与完整历史聊天记录 + 全端简体中文汉化。

---

## 🛠️ 本地开发与自行编译

> 普通用户直接用上方的「一行安装命令」或下载 Releases 预编译包即可，无需自行编译。

- **环境要求**：Node.js 18+；如需修改桌面引擎需要 Rust（`x86_64-pc-windows-gnu`）；如需修改 Android App 需要 JDK 17+ 与 Android SDK 36。
- **启动桥接服务**：
  ```bash
  git clone https://github.com/hhsbjbsj/AntigravityMobile.git
  cd AntigravityMobile
  npm install
  node src/http-server.mjs
  ```
- **GitHub Actions 自动构建**：推送代码后，[`.github/workflows/build-apk.yml`](.github/workflows/build-apk.yml) 会并行编译 Android APK 与 Windows 便携压缩包（内置最新 `desktop-helper.exe`），并自动发布到 GitHub Releases。

---

## ❓ 常见问题排查

| 问题 | 解决方法 |
|------|----------|
| **电脑端启动后看不到窗口？** | 若启动的是「托盘版」，程序会静默驻留在屏幕右下角系统托盘（`^` 折叠图标内），右键图标即可打开扫码页、复制地址或查看状态。 |
| **手机搜不到局域网电脑** | 确认手机和电脑在同一局域网且 Windows 防火墙放行了端口 `5000`（TCP）与 `5001`（UDP）；若在不同网络，推荐两边安装 [Tailscale](https://tailscale.com/download) 并扫码/填 Tailscale IP 连接。 |
| **远程桌面黑屏或看不到副屏** | 确认电脑端 `desktop-helper.exe` 正常运行；点击屏幕顶部工具栏 `屏1·主 / 屏2` 可随时切换显示器。 |
| **无法拖拽窗口** | 在屏幕页面长按窗口标题栏约 0.3 秒感受到震动反馈后拖动，或直接点一下工具栏的「拖拽锁定（手掌图标）」即可单指随意拖拽。 |
| **配额不显示** | 确认 Antigravity 以调试端口运行（通过本工具启动会自动附加 `--remote-debugging-port=9333`）且窗口未最小化；安装官方 `agy` CLI 后可实现完全静默实时读取。 |
| **切到后台收不到通知** | 在手机端「设置」开启「后台保活服务」，并在手机系统设置中关闭本 App 的电池优化（允许后台高耗电/自启动）。 |

---

## 📜 开源协议与致谢

本项目采用 **MIT License** 开源，详见 [LICENSE](LICENSE)。

感谢以下优秀的开源项目与社区灵感：
- 早期代码基础源自 [AvenalJ/AntigravityMobile](https://github.com/AvenalJ/AntigravityMobile) 及其 Android / Rust 桌面助手分支
- 用量统计与可视化分析大屏灵感参考 [ATtacK030130/antigrative-dashboard](https://github.com/ATtacK030130/antigrative-dashboard)
- 局域网发现、托盘体验与多主机交互思路参考 [GHSaiMo/antigravity-mobile](https://github.com/GHSaiMo/antigravity-mobile)
- 桌面采集底层使用开源库 [`scrap`](https://crates.io/crates/scrap) 与 [`openh264`](https://crates.io/crates/openh264)
