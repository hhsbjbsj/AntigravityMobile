# Antigravity 移动版（中文适配版）

面向 [Google Antigravity](https://antigravity.google)（已适配最新 **v2.42+ App / IDE** 及 **Gemini 4 Neon / Carbon / Hydrogen / Helium / Orchestrator / Claude 5.5** 系列模型）的移动端控制面板、原生 Android 客户端与全桌面远程控制工具。随时通过手机查看对话、驱动智能体、浏览代码、管理 Git、查看配额并远程操作桌面。

> 基于 [AvenalJ/AntigravityMobile](https://github.com/AvenalJ/AntigravityMobile) 与原生 Android / Rust 桌面助手分支持续增强，已完成最新 Antigravity 兼容性升级、多项核心缺陷修复与全端简体中文汉化。

## 🚀 直接下载与一行安装（推荐，免编译开箱即用）

**Windows 电脑端一行自动安装（自动下载最新版便携包 + 依赖 + 桌面托盘快捷方式 + 弹出高清扫码页）：**

```powershell
# 国内镜像加速（推荐）
irm https://ghfast.top/https://raw.githubusercontent.com/hhsbjbsj/AntigravityMobile/main/scripts/install.ps1 | iex

# GitHub 官方源
irm https://raw.githubusercontent.com/hhsbjbsj/AntigravityMobile/main/scripts/install.ps1 | iex
```

或者前往 [**Releases 最新版本页**](https://github.com/hhsbjbsj/AntigravityMobile/releases/latest) 手动下载两个文件：

1. **电脑端（Windows）**：下载 `AntigravityMobile-v*-Windows.zip`（内置预编译 `desktop-helper.exe` 双屏助手）→ 解压后双击 **`start-tray.bat`**（右下角系统托盘无黑框运行，支持开机自启）或 **`start.bat`**（控制台模式）。
2. **手机端（Android）**：下载 `AntigravityMobile-v*-Android.apk` 安装到手机 → 同 Wi-Fi 下直接点 **「搜局域网电脑」** 一键连接，或点击 **「扫码一键连接」** / **「粘贴链接」**（以后新版本可在手机「设置 → 检查更新」直接应用内升级）。

<p align="center">
  <img src="screenshots/screenshot.png" width="620" alt="管理后台界面" style="border:1px solid #30363d;border-radius:8px;" />
</p>

## 核心功能

- **📱 原生 Android 客户端**（[`android/`](android/)）— 基于 Kotlin + Jetpack Compose（Material 3，Android 12+ 支持 Material You 动态壁纸取色），通过局域网或 **Tailscale** 连接桥接服务：原生结构化实时对话（支持查看产物、回答多选提问与切换历史对话）、文件浏览器与上传/下载、Git 工作区管理（暂存/撤销/提交/分支切换）、模型配额监控、剪贴板双向同步与全桌面远程屏幕操控。详见 [`android/README.md`](android/README.md)。
- **🖥️ 全桌面远程控制**（[`rust-helper/`](rust-helper/)）— 轻量级 Rust 桌面助手（`desktop-helper.exe`），支持整屏实时推流（JPEG / H.264）及原生键鼠注入（单击、双击、按住拖拽、三指滚动、粘滞修饰键），并内置 Node 桥接服务进程守护，双击即可拉起整套服务。
- **🧙 交互式初始化向导**（`/setup`）— 带实时状态检测的 6 步向导：自动或手动配置 Antigravity 路径、启用 CDP 启动、一键编译并启动桌面助手（实时流式构建日志）、Tailscale 组网指引与手机配对检测。
- **🔄 远程账号切换**（`/switch`）— 支持从手机远程在「默认账号」与「小号（`Antigravity_Account2`）」之间一键重启切换，自动附带 CDP 调试端口并重置连接缓存。
- **🔐 设备配对与安全认证** — 手机输入 6 位配对码即可获取长期设备令牌，所有键鼠输入与敏感操作均受配对保护；可选叠加 4–6 位 PIN 码（含 IP 速率限制：5 次失败锁定 15 分钟），管理后台 `/admin` 默认仅限本机访问。
- **🌐 移动端网页版 & 精简版** — 浏览器直连无需装 App，支持完整模式（`/`）与低带宽精简模式（`/minimal`），具备实时对话流、语法高亮代码预览/编辑、配额监测、快捷指令与任务队列。
- **⚙️ 管理后台**（`/admin`，仅本机可访问）：
  - 自动同意命令弹窗（已完整修复并适配 Antigravity 2.x 结构化对话流，支持中英文按钮）
  - 动态合并最新模型列表（优先读取实时配额接口 + 兼容 Gemini Neon / Carbon / Helium / Hydrogen / Orchestrator / Claude 5.5）
  - 快捷指令管理、移动端主题与界面定制、多窗口 CDP 切换、活动日志
  - 可选 Cloudflare 临时公网隧道（推荐优先使用 Tailscale）
  - 可选 Telegram 机器人推送通知（默认关闭，开启后支持完成/需要输入/报错/低配额提醒与内联审批按钮）

## 快速开始

**环境要求：** Node.js 18+、已安装 Antigravity。可选：Rust 工具链（编译桌面助手）、[Tailscale](https://tailscale.com)（推荐用于手机远程连接）、`cloudflared`（如需公网临时隧道）。

**平台支持：** 主要在 **Windows 11** 下开发与测试。桌面助手（屏幕推流 + 键鼠控制）、远程切换账号和配额查询目前仅支持 Windows；网页仪表盘、对话、文件与 Git 功能跨平台可用。

```bash
git clone https://github.com/hhsbjbsj/AntigravityMobile.git
cd AntigravityMobile
npm install
node src/http-server.mjs
```

也可以直接双击项目根目录的 **`start.bat`**（会自动启动带 CDP 调试端口的 Antigravity 并拉起后端服务，同时打印本机局域网 IP 和 Tailscale IP）。

服务启动后，在电脑浏览器打开 **`http://localhost:5000/setup`**，按向导步骤即可完成全部配置。

日常使用（编译过桌面助手后）：直接双击 `rust-helper/target/release/desktop-helper.exe`，它会自动同时拉起桌面采集服务和 Node 桥接服务。

- 管理后台：`http://localhost:5000/admin`
- 初始化向导：`http://localhost:5000/setup`
- 远程切换账号：`http://localhost:5000/switch`
- 手机访问（局域网 / Tailscale）：`http://<电脑IP>:5000`

桥接服务默认在单个端口 **`5000`** 上同时提供 HTTP 和 WebSocket 服务（可在 `data/config.json` → `server.port` 修改）。CDP 默认端口为 **`9333`**。

## 系统架构

```
┌────────────────────────────────────────────────────────────────┐
│  你的电脑（Windows）                                             │
│                                                                 │
│  Antigravity ◄── CDP (9333) ──► Node 桥接 (:5000) ◄── WS ──►    │
│   (2.x App / IDE)                  │            desktop-helper  │
│                                    │             (采集 + 键鼠)   │
│                       HTTP + WebSocket（单端口）                 │
│                                    │                            │
└────────────────────────────────────┼────────────────────────────┘
                             局域网 / Tailscale
                                     │
                           手机 📱（Android App / 浏览器）
```

| 组件 | 说明 |
|------|------|
| `src/http-server.mjs` | Express 服务、REST API、WebSocket 桥接、向导接口与远程切号接口 |
| `src/antigravity-dom.mjs` | Antigravity 2.x / IDE 界面 DOM 抓取与结构化对话解析（支持中英文） |
| `src/chat-stream.mjs` | 基于 CDP 的对话轮询、2.x/1.x 自动同意与通知触发 |
| `src/cdp-client.mjs` | Chrome DevTools Protocol 客户端（模型/模式读写、输入注入、截图） |
| `src/helper-bridge.mjs` | 与 Rust 桌面助手的本机连接（接收视频帧、下发键鼠指令） |
| `src/pairing-service.mjs` | 设备配对管理（持久化配对码与每设备独立令牌） |
| `src/git-service.mjs` | Git 工作区状态、差异、暂存、提交与分支接口（出于安全不提供 push） |
| `src/supervisor-service.mjs` | AI 监督者 — 基于本地 Ollama 的自动巡检、异常恢复与任务队列 |
| `src/telegram-bot.mjs` | 可选 Telegram 提醒与内联审批机器人（默认关闭） |
| `src/tunnel.mjs` | Cloudflare Quick Tunnel 临时公网隧道管理 |
| `src/config.mjs` | JSON 持久化配置存储（`data/config.json`） |
| `src/quota-service.mjs` | Antigravity 语言服务器实时配额轮询（Windows） |
| `src/launcher.mjs` | 一键启动编排器（服务、CDP 与 Antigravity 进程管理） |
| `rust-helper/` | `desktop-helper` — 桌面采集（scrap）、键鼠注入（enigo）、H.264 与守护进程 |
| `android/` | 原生 Android 客户端（Kotlin + Jetpack Compose + Material You） |

## 常用配置

### 服务端口

默认端口为 `5000`，可在首次运行生成的 `data/config.json` 中修改 `server.port`。

### PIN 码认证

可在设备配对基础上叠加 4–6 位数字 PIN 码：

```bash
MOBILE_PIN=1234 node src/http-server.mjs
```

在管理后台「服务」页面可查看认证状态或点击 **清除 PIN** 关闭认证。

### 远程访问 — Tailscale（推荐）

在电脑和手机上均安装 [Tailscale](https://tailscale.com/download) 并登录同一账号，手机访问 `http://<电脑Tailscale-IP>:5000` 即可实现端到端加密的异地访问，无需公网暴露端口。

### 远程访问 — Cloudflare 隧道（可选）

1. 在电脑安装 `cloudflared`
2. 先在管理后台启用 PIN 认证
3. 进入管理后台 → **远程访问** → 点击 **启动隧道**，生成随机 `*.trycloudflare.com` 地址与二维码

### Telegram 机器人（可选，默认关闭）

1. 通过 [@BotFather](https://t.me/BotFather) 创建机器人获取 Token，通过 [@userinfobot](https://t.me/userinfobot) 获取你的 Chat ID
2. 进入管理后台 → **Telegram** → 填入并保存连接
3. 按需开启完成提醒、等待输入、错误、低配额等开关

### CDP 调试端口

通过初始化向导、`start.bat` 或 `scripts/start-antigravity-2.0-debug.bat` 启动时会自动附加 `--remote-debugging-port=9333`。也可手动启动：

```bash
Antigravity.exe --remote-debugging-port=9333
```

桥接服务也会自动扫描 Antigravity 数据目录下的 `DevToolsActivePort` 文件，无需固定死端口即可自动发现运行中的实例。

## 目录结构

```
├── android/                    # 原生 Android 客户端（Compose / Material You）
├── rust-helper/                # desktop-helper：桌面采集 + 键鼠注入 + 守护进程
├── public/
│   ├── index.html              # 移动端完整网页面板
│   ├── minimal.html            # 移动端精简版（仅对话）
│   ├── admin.html              # 管理后台
│   ├── setup.html              # 交互式初始化向导
│   └── css/, js/               # 前端样式与逻辑
├── src/                        # Node 桥接服务源码
├── scripts/
│   ├── start-bridge.bat        # 仅启动桥接服务（供桌面助手守护调用）
│   └── start-antigravity-2.0-debug.bat   # 带 CDP 启动 Antigravity 2.0
├── start.bat                   # Windows 一键启动脚本
├── data/                       # 运行时配置与会话数据（已加入 gitignore）
└── screenshots/                # 界面预览截图
```

## 常见问题排查

| 问题 | 解决方法 |
|------|----------|
| CDP 未连接 | 通过 `/setup` 向导、`start.bat` 或手动附加 `--remote-debugging-port=9333` 启动 Antigravity |
| 手机无法访问 | 检查手机与电脑是否在同一 Wi-Fi 或 Tailscale 均已登录；确认访问端口为 `5000`；检查 Windows 防火墙 |
| 屏幕标签黑屏 / 无法操控 | 确认 `desktop-helper.exe` 正在运行且 Antigravity 窗口未最小化 |
| 手机点击无反应 / 403 | 需先完成设备配对：在 App「设置」输入电脑控制台或 `/setup` 显示的 6 位配对码 |
| 自动同意未生效 | 确认管理后台顶部 CDP 状态为绿色已连接，并在「概览」打开自动同意开关 |
| 配额不显示 | 桥接服务采用三层自动回退：① 优先调用官方 `agy usage --json`（静默无打扰，Windows 可在 PowerShell 运行 `irm https://antigravity.google/cli/install.ps1 \| iex` 一键安装）；② 未装 CLI 时通过 CDP 自动读取 Antigravity 窗口里的「模型与用量」面板（请确保窗口未最小化）；③ 兼容旧版语言服务。 |
| 忘记 PIN 码 | 在管理后台 → **服务** 页面点击 **清除 PIN** |
| Telegram 无通知 | 默认关闭，请检查 Token / Chat ID 是否正确，点击「发送测试消息」验证 |
| 隧道无法启动 | 请确认已安装 `cloudflared` 且已启用 PIN 码认证 |

如需查看完整调试日志，可直接运行：

```bash
node src/http-server.mjs
```

## 开源协议与致谢

MIT License — 详见 [LICENSE](LICENSE)。

- 原始项目：[AvenalJ/AntigravityMobile](https://github.com/AvenalJ/AntigravityMobile)
- 原生 Android 客户端与 Rust 桌面助手：XyourP Websolution UG (haftungsbeschränkt)
- 桌面采集与输入控制基于 MIT 协议的 [`scrap`](https://crates.io/crates/scrap) 与 [`enigo`](https://crates.io/crates/enigo)
- 配额监控灵感来自 [Antigravity Cockpit](https://marketplace.visualstudio.com/items?itemName=jlcodes.antigravity-cockpit)
