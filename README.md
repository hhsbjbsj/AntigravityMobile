<div align="center">

# 🚀 Antigravity 手机伴侣（AntigravityMobile v3.0）

**专为 Google Antigravity 与高帧率 PC 游戏串流打造的全栈中文移动端旗舰控制中心**

原生 Android 客户端 · 零黑窗 Windows 托盘引擎 · HEVC 16M 60fps 硬件音画串流 · 原神 / 崩铁深度适配 · Antigrative 用量全景大屏

[![最新版本](https://img.shields.io/github/v/release/hhsbjbsj/AntigravityMobile?label=%E6%9C%80%E6%96%B0%E7%89%88%E6%9C%AC&color=2563eb&style=flat-square)](https://github.com/hhsbjbsj/AntigravityMobile/releases/latest)
[![下载量](https://img.shields.io/github/downloads/hhsbjbsj/AntigravityMobile/total?label=%E6%80%BB%E4%B8%8B%E8%BD%BD&color=16a34a&style=flat-square)](https://github.com/hhsbjbsj/AntigravityMobile/releases/latest)
[![平台支持](https://img.shields.io/badge/%E5%B9%B3%E5%8F%B0-Windows%20%2B%20Android-6366f1?style=flat-square)](#-30-%E7%A7%92%E5%BF%AB%E9%80%9F%E4%B8%8A%E6%89%8B)
[![开源协议](https://img.shields.io/badge/%E5%8D%8F%E8%AE%AE-MIT-f59e0b?style=flat-square)](LICENSE)

[📥 下载最新版（Windows + Android）](https://github.com/hhsbjbsj/AntigravityMobile/releases/latest) · [⚡ 一行安装命令](#-30-秒快速上手) · [🎮 60fps 硬件串流](#-60fps-hevc-原画串流与原神崩铁深度适配) · [✨ 核心特性](#-核心特性全景) · [❓ 常见问题](#-常见问题排查)

</div>

---

> **项目定位与安全承诺**：本项目由 `hhsbjbsj` 面向最新 **Antigravity App / IDE**（全面兼容 Gemini Neon / Carbon / Hydrogen / Helium / Orchestrator 与 Claude 系列模型）与 **Windows 高帧率低延迟游戏串流** 深度打造并独立维护。
> - **坚持单账号、零风控原则**：绝不读取/提取 Google 账号凭证、不提供切号池；
> - **游戏串流安全合规**：所有键鼠控制均通过纯 Windows 原生 `SendInput` 硬件扫描码（零内存读取、零 DLL 注入、零 Hook），所有通信均在局域网或 Tailscale 私有加密网络内直连完成。

---

## ⚡ 30 秒快速上手

### 第一步：Windows 电脑端一键部署

**💻 Windows 10 / 11 一行自动安装**（PowerShell 粘贴即可：自动下载便携包 + 依赖 + 桌面托盘快捷方式 + 弹出扫码页）：

```powershell
# 国内镜像加速（推荐）
irm https://ghfast.top/https://raw.githubusercontent.com/hhsbjbsj/AntigravityMobile/main/scripts/install.ps1 | iex

# GitHub 官方源
irm https://raw.githubusercontent.com/hhsbjbsj/AntigravityMobile/main/scripts/install.ps1 | iex
```

> **手动下载方式**：前往 [**Releases 最新版本页**](https://github.com/hhsbjbsj/AntigravityMobile/releases/latest) 下载 `AntigravityMobile-v*-Windows.zip`，完整解压后双击 **`点我一键启动.bat`**（或 `start-tray.bat` 托盘版 / `start.bat` 控制台版）。首次弹出管理员 UAC 框请点「是」，以解锁游戏与高权限窗口操控。

### 第二步：手机端安装与秒连（Android 10+）

1. 前往 [**Releases 最新版本页**](https://github.com/hhsbjbsj/AntigravityMobile/releases/latest) 下载并安装 `AntigravityMobile-v*-Android.apk`。
2. 打开 App，任选一种连接方式（**零手动输 IP**）：
   - **📡 搜局域网电脑（推荐）**：手机与电脑在同一 Wi-Fi 下，点击自动扫描 UDP 广播秒连。
   - **📷 扫码一键连接**：竖屏离线扫码（无需谷歌框架），扫描电脑托盘页或终端二维码自动并行探测 Tailscale 与局域网地址。
   - **🔗 粘贴链接 / 多主机保存**：自动记住家中/公司多台主机，顶部标题栏一键切换。
3. **永久固定签名 & 一键更新**：在手机端 **「设置 → 检查更新」** 即可自动检测 GitHub 最新 Release（支持国内镜像自动回退）并直接覆盖安装，无需卸载重装。

---

## 🎮 60fps HEVC 原画串流与原神/崩铁深度适配

`v2.5` → `v3.0` 全链路自研重构，媲美专业串流软件的掌机体验：

### 🎬 硬件 HEVC (H.265) 16Mbps 原画 + 0W 休眠
- **全链路 GPU 硬编硬解**：Windows 端直连 NVIDIA `hevc_nvenc` / AMD `hevc_amf`（`p3 + multipass qres + BT.709` 影院级色彩），手机端直出高通/联发科低延迟硬件解码器 `SurfaceView`（零拷贝渲染，自动兼容 H.264 回退）。
- **四档画质 + 局域网/5G 自动切换**：`流畅60 (6M)` · `超清 (11M)` · `原画 (16M)` · `省流 (720p30)` · `桌面 (JPEG)`；在家局域网自动切高码率 60fps，出门切 5G / Tailscale 自动降档防卡顿，各自记住你的画质偏好。
- **UDP 5002 交错前向纠错 (FEC) + 实时 GPU 调度**：自研交错 XOR FEC 抗 5GHz Wi-Fi 突发丢包，配合内核实时 GPU 调度优先级与零等待 RTP 管道，大规模打怪特效满屏依旧丝滑 `60fps / 0 丢帧`。
- **0W 闲置自动休眠**：退出屏幕页或锁屏 6 秒后自动停掉显卡编码进程，电脑 GPU 占用降为 0%，再次点开秒级唤醒。

### 🔊 48kHz 立体声低延迟电脑原声
- 原生 Windows **WASAPI Loopback** 捕获系统音频，经 4:1 自愈 IMA-ADPCM 编码复用 UDP 5002 端口直传手机 `AudioTrack (LOW_LATENCY)`；全屏浮窗一键开/关声音，静音或切页时 0% 额外 CPU/流量消耗。

### ⚔️ 原神 5.x + 崩坏：星穹铁道 3.x 专属操控体验
- **自动识别前台游戏秒换配置**：电脑切进 `YuanShen.exe` / `StarRail.exe` 自动切换对应键鼠方案；也支持在全屏顶栏（`⚔️ 原神 ▾`）一键切换内置或无限套自定义配置。
- **崩铁智能战斗隐藏**：自动检测电脑光标状态——大世界跑图自动显示摇杆/秘技/攻击；进入回合制战斗、模拟宇宙或菜单界面时自动隐去探索按键，只保留 `R 拍/技 · 自动 V · 倍速 B · Esc`，原生战技/普攻/大招按钮 100% 无遮挡直接点击！
- **可折叠扩展键抽屉（`扩展 ▾`）**：战斗高频按键常驻屏幕，`Z 小道具 / T 特殊交互 / R 瞄准 / M 地图 / B 背包 / Alt / Esc / Tab` 整齐收进左上角小胶囊，不挡视线，展开后同样支持长按（如长按 `Z` 呼出原神小道具轮盘）；进入 `✏️` 编辑模式可随时把任意按键在「常驻屏幕」与「扩展栏」间互移。
- **摇杆满推自动疾跑 + 零占位组合键**：
  - 摇杆推满外圈（`>88%`）自动按住 `Shift` 疾跑并亮起绿色光环（崩铁默认开启，任意游戏均可在 `✏️` 编辑栏一键开关）；
  - **零占位原神秒切大招**：轻点 `1 / 2 / 3 / 4` 正常切人，**长按（`≥220ms`）自动触发 `Alt+1~4` 切人秒放元素爆发**，不增加一颗多余按钮！编辑栏也支持自由绑定 `Alt+1~4` / `Alt+Tab` 组合键。
- **零按钮智能手势引擎**：3D 开放世界单指滑动丝滑转视角；打开大地图或背包时自动切换为单指拖拽地图 + 双指缩放，完全像原生手游！
- **实体蓝牙 / USB-C 拉伸手柄直连**：原生接管 Xbox / PlayStation / 小鸡 / Backbone 等物理手柄（双摇杆 + 扳机 + 十字键切人 + 原神/崩铁双映射）；一旦操作实体手柄自动隐藏虚拟触控键变身纯粹掌机，左下角随时一键恢复触控。

---

## ✨ Antigravity AI 控制中心特性全景

### 💬 原生结构化对话 & 模型推理滑块 & 会话内 Diff 抽屉
- **ChatGPT 级原生 Compose 富文本排版**：精致字号与呼吸行距、清晰段落留白、列表悬挂缩进、行内代码徽章高亮、可一键复制的独立代码块卡片与产物全屏预览。
- **模型切换 + GPT 风格推理强度滑块**：输入框上方一键切换 Gemini / Claude / Orchestrator 模型及 4 档推理深度（低 / 中 / 高 / 超高）。
- **行内交互与审批 & 会话内 Diff 抽屉**：手机上直接点选多选方案、同意/拒绝工具调用、查看实时步骤清单与定时倒计时，并随时滑出当前工作区红绿增删 Diff。

### 📊 Antigrative 全景用量大屏 & 4×2 桌面小组件
- **三层自动回退配额读取**（官方 CLI → CDP 面板 → 语言服务），精准展示 Gemini / Claude 5 小时与每周额度与重置倒计时。
- **原生 Canvas 数据大屏**：实时 TPS / 缓存命中率 / 上下文占用、**12 周活跃热力图**、**14 天 Token 消耗冰山图**、**24 小时编码作息分布** 与 **各模型费用拆解**。
- **4×2 手机桌面小组件**：免开 App 直接在桌面查看电脑在线状态、AI 运行/等待状态与剩余额度。

### 🔔 实时可交互通知 · Android 16 实况胶囊 · 防休眠挂机
- **通知栏直接点选与快捷回复**：AI 等待你的选择或指令时，可直接在通知栏点选项或快捷回复；支持后台保活与 Android 16 实况胶囊。
- **Windows 防休眠防锁屏挂机**：自动保持系统与屏幕唤醒（设置页可一键开关），远程挂机跑长任务不断连。
- **多屏远程桌面 + 文件互传 + 本地 Git 工作台**：支持 DXGI 多显示器动态切换、触控/鼠标双模式长按拖拽窗口、多主机一键切换、文件打包下载/上传与本地 Git Diff/提交。

---

## 🏗️ 系统架构

```text
┌─────────────────────────────────────────────────────────────────────────────┐
│  你的 Windows 电脑（托盘零黑窗模式 / 控制台模式）                             │
│                                                                             │
│  Antigravity App/IDE ◄── CDP (9333) ──► Node 桥接服务 (:5000 / UDP 5001)     │
│   · 完整对话流 / 模型 / 审批               │   ▲                             │
│   · 实时配额 / 本地转录统计                 │   │ 本机 WS (:47632)            │
│                                           │   ▼                             │
│                                           │ desktop-helper.exe (Rust)       │
│                                           │  · NVENC/AMF HEVC 60fps + 0W休眠 │
│                                           │  · WASAPI 48kHz 音频 + UDP FEC   │
│                                           │  · Win32 SendInput 硬件扫描码    │
└───────────────────────────────────────────┼─────────────────────────────────┘
         局域网 UDP 发现 / 扫码 / Tailscale  │  直连 UDP :5002 (音画 + 视角)
                                            │
                            📱 原生 Android 客户端（Kotlin 2.0 + Compose M3）
                              · HEVC 60fps 硬件直出 + WASAPI 原声 + 实体手柄
                              · 原神/崩铁智能键位 · AI 对话/Diff/用量大屏/小组件
```

---

## 📈 演进里程碑

- **`v3.0.0`（旗舰里程碑）**：新增**摇杆满推自动疾跑（外圈绿环提示）**、**零占位组合键（原神长按 `1/2/3/4` 触发 `Alt+1~4` 切人秒放大招 + 编辑器自由绑定组合键）**、**实体手柄接入自动隐藏虚拟触控层**；精简移除无人使用的 macOS CI 构建，Windows + Android 全线绿灯发布。
- **`v2.11–v2.12`**：新增左上角**可折叠扩展键抽屉（`扩展 ▾`）**与常驻/抽屉自由互移；补全原神 5.x（`Z/T/R`）与崩铁 3.x（`R/Tab`）全套现代键位。
- **`v2.9–v2.10`**：新增 **WASAPI 48kHz 低延迟电脑原声串流**、**蓝牙/USB-C 实体手柄直连**、**局域网/5G 自动切换画质**、**前台游戏自动识别切换配置** 与 **崩铁进战斗/菜单自动隐藏探索键**。
- **`v2.7–v2.8`**：升级 **HEVC 16Mbps 原画 BT.709 影院色彩** 与 **多游戏独立键鼠配置库**（原神 / 崩铁 / 动作 FPS / 键鼠轻控 / 自定义）。
- **`v2.5–v2.6`**：全链路升级 **HEVC (H.265) 硬件编码 + 0W 闲置自动休眠 + UDP 5002 交错 FEC + 内核级 GPU 实时调度**，彻底消除打怪掉帧。
- **`v2.0–v2.4`**：推出 60fps 硬件视频串流引擎、虚拟手柄映射、3D 自由转视角与自动大地图拖拽手势。
- **`v1.3–v1.9`**：原生中文界面、ChatGPT 级富文本排版、模型推理滑块、Antigrative 用量大屏、4×2 小组件、实况胶囊、多屏远程桌面、UAC 提权控屏与固定签名自更新。

---

## ❓ 常见问题排查

| 问题 | 解决方法 |
|------|----------|
| **电脑端启动后看不到窗口？** | 托盘版会静默驻留在屏幕右下角系统托盘（`^` 折叠图标内），右键图标即可打开扫码页、重启服务或查看状态。 |
| **游戏画面里某些窗口点不动？** | 请以管理员身份启动电脑端（双击 `点我一键启动.bat` 弹 UAC 点「是」）；如仍无效，检查 Windows 安全中心是否误拦了 `desktop-helper.exe` 并放行。 |
| **手机端想只听手机声音、电脑不外放？** | Windows 系统的 WASAPI Loopback 捕获依赖系统播放通道，若在 Windows 音量合成器里静音输出设备会导致手机也同步静音；建议直接调低实体音箱旋钮或插上耳机/虚拟音频口，即可独享手机端 48kHz 原声。 |
| **原神怎么快速切人秒放大招？** | 无需额外按键！直接**长按右侧 `1 / 2 / 3 / 4`（约 0.2 秒感受到震动）**即可自动发送 `Alt+1~4` 切人并瞬间释放元素爆发。 |
| **手机搜不到局域网电脑？** | 确认手机和电脑在同一局域网且 Windows 防火墙放行了端口 `5000` (TCP)、`5001` (UDP) 与 `5002` (UDP)；跨网推荐使用 [Tailscale](https://tailscale.com/download) 扫码秒连。 |

---

## 📜 开源协议与致谢

本项目采用 **MIT License** 开源，详见 [LICENSE](LICENSE)。

感谢以下优秀的开源项目与社区灵感：
- 早期代码基础源自 [AvenalJ/AntigravityMobile](https://github.com/AvenalJ/AntigravityMobile)
- 用量统计与可视化分析大屏灵感参考 [ATtacK030130/antigrative-dashboard](https://github.com/ATtacK030130/antigrative-dashboard)
- 局域网发现、托盘体验与多主机交互思路参考 [GHSaiMo/antigravity-mobile](https://github.com/GHSaiMo/antigravity-mobile)
