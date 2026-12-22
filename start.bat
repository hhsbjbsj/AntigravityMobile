@echo off
chcp 65001 >nul
title Antigravity Mobile 桥接服务
cd /d "%~dp0"
set MOBILE_SKIP_AUTH_PROMPT=1

echo ===================================================
echo   Antigravity Mobile 移动端桥接服务 (中文版)
echo ===================================================
echo.
echo 正在停止端口 5000 上的旧进程...
for /f "tokens=5" %%a in ('netstat -aon ^| findstr :5000 ^| findstr LISTENING') do taskkill /F /PID %%a >nul 2>&1

echo.
echo 正在启动服务... 请查看下方连接地址：
echo 请保持此窗口开启（可最小化）。
echo ===================================================
echo.

node "%~dp0src\http-server.mjs"
pause
