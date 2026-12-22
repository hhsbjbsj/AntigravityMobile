# Antigravity 手机伴侣 — 原生 Android 客户端

基于 **Kotlin 2.0 + Jetpack Compose（Material 3，Android 12+ 自动支持 Material You 动态取色）** 开发的原生 Android 客户端，通过局域网或 **Tailscale** 私有网络连接到电脑端运行的 Antigravity 桥接服务（`../src/http-server.mjs`）。

## 核心功能模块

| 模块 | 说明 |
|------|------|
| **极速连接与多主机** | UDP `5001` 局域网自动发现、内置离线竖屏扫码（`MIXED_SCAN`，零 GMS 依赖）、粘贴短链直连、Tailscale + 局域网并行测速探活；支持保存并在顶部一键切换多台电脑主机 |
| **结构化对话 & Diff 抽屉** | 完整历史聊天记录同步、思考步骤折叠、产物（Artifact）全屏查看、行内审批与多选回复、顶部一键滑出工作区变更 Diff 抽屉、切换目标窗口（`2.0 \| IDE`）与模型 |
| **Antigrative 用量大屏** | 实时配额与耗尽预测（Gemini / Claude 5h & 周额度）、对话顶部实时指标条（TPS / 缓存命中率 / 上下文占用）、12 周活跃热力图、14 天 Token 冰山图、24 小时作息图与统一模型费用拆解 |
| **4×2 手机桌面小组件** | `QuotaWidgetProvider` 桌面实时看板：展示在线状态、智能体状态与 Gemini / Claude 剩余额度，支持点击刷新与直达 App |
| **实时互动通知与胶囊** | 智能体等待选择或输入时推送可交互通知（直接点选项按钮或快捷回复文字）、可选前台保活服务（`AgentKeepAliveService`）、Android 16 实况胶囊（Live Updates） |
| **多屏全屏远程桌面** | 配合电脑端 `desktop-helper.exe` 实时推流，支持多显示器切换（`屏1·主 \| 屏2`）、横屏沉浸全屏与折叠 HUD、WebSocket 低延迟鼠键转发、触控/鼠标双模式长按拖拽窗口与一键拖拽锁定 |
| **文件与 Git 工作台** | 目录浏览、语法高亮预览、多选打包 ZIP 下载、手机上传文件到电脑；Git 分支切换、彩色 Diff、暂存/撤销与本地提交（出于安全不提供远程 push） |
| **应用内自动更新** | `AppUpdater` 直连 GitHub Releases 检测新版本（内置 `ghfast.top` 国内镜像自动回退），下载完成后通过 `FileProvider` 一键拉起系统安装 |

## 构建 APK

### 方式一：GitHub Actions 自动构建（推荐）

推送代码到 `main` 后，仓库内置的 `.github/workflows/build-apk.yml` 会自动使用持久化缓存密钥签名并编译生成中文版 APK，同时发布至仓库的 [**Releases 页面**](https://github.com/hhsbjbsj/AntigravityMobile/releases/latest)。

### 方式二：本地命令行构建

需要 **JDK 17+** 与 **Android SDK**（`android-36`、build-tools `35.0.0`），并在 `android/local.properties` 配置 `sdk.dir=...`。

```bash
cd android
./gradlew assembleDebug
# 输出：app/build/outputs/apk/debug/app-debug.apk
```

## 技术规格

- Min SDK 29（Android 10），Target/Compile SDK 36，Kotlin 2.0，Jetpack Compose Material 3。
- 核心依赖：OkHttp、kotlinx-serialization、DataStore、Coil、`zxing-android-embedded`（离线扫码）。
