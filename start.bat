@echo off
chcp 65001 >nul
title Antigravity Mobile 移动伴侣（整套启动）
cd /d "%~dp0"
set MOBILE_SKIP_AUTH_PROMPT=1

echo ===================================================
echo   Antigravity Mobile 移动伴侣 — 一键启动整套服务
echo ===================================================
echo.

:: 0. 检查 Node.js 环境
where node >nul 2>&1
if errorlevel 1 (
    echo [错误] 未检测到 Node.js，请先安装 Node.js 18 或以上版本！
    echo 下载地址: https://nodejs.org/
    echo 或在 PowerShell 执行: winget install OpenJS.NodeJS.LTS
    echo.
    pause
    exit /b 1
)

:: 首次运行自动安装 Node 依赖
if not exist "%~dp0node_modules\" (
    echo [首次运行] 正在自动安装运行依赖 (npm install)...
    call npm install --omit=dev
    if errorlevel 1 (
        echo [错误] 依赖安装失败，请检查网络后重试。
        pause
        exit /b 1
    )
    echo 依赖安装完成！
    echo.
)

:: 1. 若 Antigravity 未运行，自动以远程调试模式（端口 9333）启动
tasklist /FI "IMAGENAME eq Antigravity.exe" 2>nul | find /I "Antigravity.exe" >nul
if errorlevel 1 (
    if exist "%LOCALAPPDATA%\Programs\Antigravity\Antigravity.exe" (
        echo [1/3] 正在以远程调试模式（端口 9333）启动 Antigravity...
        start "" "%LOCALAPPDATA%\Programs\Antigravity\Antigravity.exe" --remote-debugging-port=9333
        timeout /t 3 /nobreak >nul
    ) else (
        echo [1/3] 未在默认路径找到 Antigravity.exe，请手动打开 Antigravity。
    )
) else (
    echo [1/3] 检测到 Antigravity 已在运行。
)

:: 2. 清理旧的桥接进程与桌面助手进程，确保加载最新代码
echo [2/3] 正在清理旧的端口 5000 服务进程...
taskkill /F /IM desktop-helper.exe >nul 2>&1
for /f "tokens=5" %%a in ('netstat -aon ^| findstr ":5000 " ^| findstr LISTENING') do taskkill /F /PID %%a >nul 2>&1

:: 3. 启动服务：若存在 desktop-helper.exe 则启动桌面远程控制 + 桥接守护，否则直接启动 Node 桥接服务
echo [3/3] 正在启动 Antigravity 移动桥接服务...
echo 请保持此窗口开启（可最小化），下方将显示局域网与 Tailscale 连接地址。
echo ===================================================
echo.

if exist "%~dp0rust-helper\target\release\desktop-helper.exe" (
    echo 检测到桌面助手 desktop-helper.exe，正在启动完整双屏控制 + 桥接守护...
    "%~dp0rust-helper\target\release\desktop-helper.exe"
) else (
    node "%~dp0src\http-server.mjs"
)
pause
