# desktop-helper（Rust 多屏桌面采集与原生键鼠引擎）

面向 **Antigravity 手机伴侣** 的轻量级 Windows 桌面引擎，负责整屏低延迟推流与跨显示器原生键鼠注入，同时守护 Node 桥接服务进程。

## 核心特性

- **多显示器 DXGI 实时采集**：基于 Win32 `EnumDisplayMonitors` 与 `scrap` 枚举全部物理显示器（含主屏标识与虚拟桌面偏移坐标），支持手机端实时热切换显示器（`monitorIndex`）。
- **原生 Win32 `SendInput` 跨屏键鼠注入**：采用 `MOUSEEVENTF_MOVE | MOUSEEVENTF_ABSOLUTE | MOUSEEVENTF_VIRTUALDESK` 虚拟桌面绝对坐标映射，精准支持多屏点击、窗口标题栏真实长按拖拽、双击拖拽与滚轮缩放。
- **非破坏式启动保护**：检测到本地已在运行 `Antigravity.exe` 时自动复用现有实例，绝不强杀正在运行的任务（仅当显式设置 `ANTIGRAVITY_FORCE_RELAUNCH=1` 时才会重启）。
- **低延迟编码与进程守护**：支持 JPEG / OpenH264 视频帧流式推送，并通过本机 WebSocket（默认 `127.0.0.1:47632`）与 Node 桥接服务通信。

## 本地编译（Windows）

本项目使用 **GNU** 工具链（无需安装 Visual Studio），配合完整 mingw-w64 GCC：

```powershell
# 首次环境配置
winget install -e --id Rustlang.Rustup
rustup default stable-x86_64-pc-windows-gnu
winget install -e --id BrechtSanders.WinLibs.POSIX.MSVCRT

# 编译 Release 版本
$wl = "$env:LOCALAPPDATA\Microsoft\WinGet\Packages\BrechtSanders.WinLibs.POSIX.MSVCRT_Microsoft.Winget.Source_8wekyb3d8bbwe\mingw64\bin"
$env:Path = "$env:USERPROFILE\.cargo\bin;$wl;$env:Path"
cargo build --release
```

编译产物位于 `target/release/desktop-helper.exe`。

## 环境变量

- `HELPER_PORT` — 本机 WebSocket 端口（默认 `47632`）。
- `HELPER_BRIDGE` — `start-bridge.bat` 路径（默认自动向上级目录探测）。
- `ANTIGRAVITY_FORCE_RELAUNCH` — 设为 `1` 时才强制重启已有 Antigravity 进程（默认关闭）。
- `RUST_LOG` — 日志级别（默认 `info`）。
