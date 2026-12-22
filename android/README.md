# Antigravity 移动版 — 原生 Android 客户端

基于 Kotlin + Jetpack Compose（Material 3，Android 12+ 自动支持 **Material You 动态取色**）开发的原生 Android 客户端，可通过局域网或 **Tailscale** 私有网络连接到电脑端运行的 Antigravity 桥接服务（`../src/http-server.mjs`）。

## 架构说明

- **单端口通信（默认 `5000`）**：桥接服务在同一端口同时提供 HTTP REST 与 WebSocket 服务。设置页中的 REST 端口与 WebSocket 端口默认均为 `5000`。
- **原生结构化对话**：客户端通过 `/api/chat/structured` 直接渲染原生对话气泡、思考步骤（可一键折叠/展开）、产物（Artifact）全屏查看器、行内审批按钮及多选交互卡片，并支持切换与新建历史对话。
- **CDP 自动发现**：桥接服务自动读取 Antigravity 数据目录下的 `DevToolsActivePort` 并辅以端口扫描，支持在顶部切换 `[2.0 | IDE]` 目标窗口。
- **全桌面实时画面**：配合电脑端 `rust-helper`（`desktop-helper.exe`），在「屏幕」标签页提供二进制 WebSocket 实时推流与 RustDesk 风格键鼠触控操控（单击、双击、按住拖拽、长按右键、三指滚动、双指缩放平移、粘滞修饰键）。

## 主要功能

| 模块 | 说明 |
|------|------|
| **对话** | 原生结构化实时对话、思考步骤折叠开关、历史对话切换与新建、产物预览、行内审批与多选回复 |
| **文件** | 浏览工作区目录树、代码语法高亮预览、多选打包 ZIP 下载到手机、从手机上传文件到电脑 |
| **Git** | 查看当前分支及领先/落后状态、已暂存/未暂存/未跟踪列表、彩色 Diff 预览、暂存/取消暂存/丢弃/本地提交与分支切换创建（出于安全不提供 push） |
| **仓库切换** | 顶部一键切换当前工作区仓库，或输入绝对路径添加新仓库 |
| **屏幕** | 电脑画面实时流，支持触控模式与虚拟鼠标模式切换、双指缩放、三指滚动、快捷修饰键（Ctrl/Alt/Shift/Win）及文本输入发送 |
| **配额用量** | 查看各模型（Gemini Neon / Carbon / Helium / Hydrogen / Orchestrator、Anthropic Claude 5.5 等）周期剩余配额与重置倒计时，低于 10% 时自动本地通知 |
| **后台提醒** | 智能体等待输入（带通知栏「同意 / 拒绝」快捷操作）、任务完成、发生错误及配额不足时推送本地通知 |
| **设置与配对** | 配置电脑 IP 与端口、测试连接、6 位配对码授权远程控制、手机与电脑剪贴板双向同步 |

## 构建 APK

### 方式一：GitHub Actions 自动构建（推荐）

推送代码到 GitHub 后，仓库内置的 `.github/workflows/build-apk.yml` 会自动编译生成中文版 APK，可在仓库的 **Actions** 页面直接下载构建产物。

### 方式二：本地命令行构建

需要 **JDK 17+** 与 **Android SDK**（`android-36`、build-tools `35.0.0`），并在 `android/local.properties` 配置 `sdk.dir=...`。

在 `android/` 目录下执行：

```bash
# 构建 Debug 版（无需签名配置）：
./gradlew assembleDebug
# 输出：app/build/outputs/apk/debug/app-debug.apk

# 构建 Release 版（需签名配置，已启用混淆与资源压缩）：
./gradlew assembleRelease
# 输出：app/build/outputs/apk/release/app-release.apk
```

### Release 签名配置（可选）

在 `android/gradle.properties` 中添加：

```properties
AGM_RELEASE_STORE_FILE=keystore/release.jks
AGM_RELEASE_STORE_PASSWORD=你的密码
AGM_RELEASE_KEY_ALIAS=antigravity
AGM_RELEASE_KEY_PASSWORD=你的密码
```

首次生成签名密钥库：

```bash
keytool -genkeypair -v -keystore keystore/release.jks \
  -storepass <密码> -keypass <密码> -alias antigravity \
  -keyalg RSA -keysize 2048 -validity 10000 \
  -dname "CN=Antigravity Mobile, O=User, C=CN"
```

## 安装与连接

1. 使用 `adb install -r app/build/outputs/apk/debug/app-debug.apk` 安装，或将 APK 传输到手机直接安装。
2. 打开 **Antigravity 移动版** → 点击 **打开设置**。
3. 填写电脑的局域网或 Tailscale IP，端口保持 `5000`，点击 **测试连接** 确认畅通。
4. 在「远程控制配对」处输入电脑桥接控制台（或 `/setup` 页面）显示的 **6 位配对码**，点击 **配对设备**。
5. 点击 **保存** 即可开始使用。

## 技术规格

- Min SDK 29（Android 10），Target/Compile SDK 36，Kotlin 2.0，Jetpack Compose Material 3。
- 精简依赖（OkHttp、kotlinx-serialization、DataStore、Coil），Release 构建自动开启 R8 压缩。
