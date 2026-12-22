@echo off
chcp 65001 >nul
REM ============================================================================
REM  Antigravity Mobile - 桥接服务启动脚本
REM  在端口 5000 (0.0.0.0) 启动 HTTP + WebSocket 桥接服务，供局域网/Tailscale 访问
REM ============================================================================
title Antigravity Mobile 桥接服务
cd /d "%~dp0.."

REM 跳过交互式 PIN 提示（Tailscale 本身作为安全边界）
set MOBILE_SKIP_AUTH_PROMPT=1

echo.
echo   正在启动 Antigravity Mobile 桥接服务 (http://0.0.0.0:5000)
echo   手机端可通过 Tailscale IP 或局域网 IP 的 5000 端口连接
echo   （请保持此窗口开启，关闭窗口将停止服务）
echo.

node src\http-server.mjs
set "EXIT_CODE=%ERRORLEVEL%"

echo.
echo   桥接服务已停止 (退出码: %EXIT_CODE%)。
REM 由 desktop-helper.exe 托管启动时 (MOBILE_SUPERVISED=1) 跳过 pause 以便自动拉起
if "%MOBILE_SUPERVISED%"=="1" exit /b %EXIT_CODE%
echo   按任意键关闭窗口。
pause >nul
