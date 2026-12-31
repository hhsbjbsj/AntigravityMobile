@echo off
chcp 65001 >nul
title Antigravity Mobile 移动伴侣（整套启动）
cd /d "%~dp0"
set MOBILE_SKIP_AUTH_PROMPT=1

echo ===================================================
echo   Antigravity Mobile 移动伴侣 — 一键启动整套服务
echo ===================================================
echo.

REM --- Check Node.js
where node >nul 2>&1
if errorlevel 1 (
    echo [错误] 未检测到 Node.js，请先安装 Node.js 18 或以上版本！
    echo 下载地址: https://nodejs.org/
    echo 或在 PowerShell 执行: winget install OpenJS.NodeJS.LTS
    echo.
    pause
    exit /b 1
)

REM --- Ensure Antigravity is launched as standard user BEFORE optional UAC elevation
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

REM --- Check Administrator elevation (required by Windows UIPI to click elevated windows such as game launchers / Task Manager)
net session >nul 2>&1
if not errorlevel 1 goto :elevated_ok
if "%MOBILE_NO_ELEVATE%"=="1" goto :standard_mode

echo [权限] 正在请求 Windows 管理员权限，以便远程操控游戏启动器/任务管理器等高权限窗口...
powershell -NoProfile -Command "try { Start-Process -FilePath 'cmd.exe' -ArgumentList '/c','\"\"%~f0\"\"' -WorkingDirectory '%~dp0' -Verb RunAs -ErrorAction Stop; exit 0 } catch { exit 1 }"
if not errorlevel 1 exit /b 0

:standard_mode
echo [提示] 当前为普通权限运行，无法远程点击管理员权限窗口（如米哈游启动器、任务管理器）。
echo        如需操控高权限窗口，请右键以管理员身份运行本脚本。
echo.
goto :after_priv

:elevated_ok
echo [权限] 已获得管理员权限，可完整操控包括米哈游启动器、任务管理器在内的所有窗口！
netsh advfirewall firewall show rule name="AntigravityMobile TCP 5000" >nul 2>&1 || netsh advfirewall firewall add rule name="AntigravityMobile TCP 5000" dir=in action=allow protocol=TCP localport=5000 profile=any >nul 2>&1
netsh advfirewall firewall show rule name="AntigravityMobile UDP 5001" >nul 2>&1 || netsh advfirewall firewall add rule name="AntigravityMobile UDP 5001" dir=in action=allow protocol=UDP localport=5001 profile=any >nul 2>&1
netsh advfirewall firewall show rule name="AntigravityMobile UDP 5002" >nul 2>&1 || netsh advfirewall firewall add rule name="AntigravityMobile UDP 5002" dir=in action=allow protocol=UDP localport=5002 profile=any >nul 2>&1
echo.

:after_priv
REM --- Auto-install dependencies on first run
if not exist "%~dp0node_modules\" (
    echo [首次运行] 正在自动安装运行依赖 npm install ...
    call npm install --omit=dev
    if errorlevel 1 (
        echo [错误] 依赖安装失败，请检查网络后重试。
        pause
        exit /b 1
    )
    echo 依赖安装完成！
    echo.
)

REM --- Clean old port 5000 / UDP 5002 / boot pre-login bridge / zombie ffmpeg capture processes
echo [2/3] 正在清理旧的服务进程与残留采集进程...
schtasks /End /TN "AntigravityMobileBoot" >nul 2>&1
taskkill /F /T /IM desktop-helper.exe >nul 2>&1
powershell -NoProfile -Command "Get-CimInstance Win32_Process -Filter \"Name='ffmpeg.exe'\" | Where-Object { $_.CommandLine -match 'ddagrab' } | ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }" >nul 2>&1
for /f "tokens=5" %%a in ('netstat -aon ^| findstr ":5000 " ^| findstr LISTENING') do taskkill /F /PID %%a >nul 2>&1

REM --- Auto hot-swap staged desktop-helper.new.exe if present
if exist "%~dp0rust-helper\target\release\desktop-helper.new.exe" (
    timeout /t 1 /nobreak >nul
    move /Y "%~dp0rust-helper\target\release\desktop-helper.new.exe" "%~dp0rust-helper\target\release\desktop-helper.exe" >nul 2>&1
    if not exist "%~dp0rust-helper\target\release\desktop-helper.new.exe" (
        echo [更新] 已自动热更新至最新版显卡硬编桌面引擎！
    )
)

REM --- Start desktop-helper + bridge
echo [3/3] 正在启动 Antigravity 移动桥接服务...
echo 请保持此窗口开启（可最小化），下方将显示局域网与 Tailscale 连接地址。
echo ===================================================
echo.

if exist "%~dp0rust-helper\target\release\desktop-helper.exe" (
    echo 检测到桌面助手 desktop-helper.exe，正在启动完整双屏控制 + 桥接守护（内置异常自动重启）...
    :helper_loop
    "%~dp0rust-helper\target\release\desktop-helper.exe"
    echo.
    echo [守护] 检测到桌面引擎意外退出，3 秒后自动清理并重启，保障长时间稳定在线...
    taskkill /F /T /IM desktop-helper.exe >nul 2>&1
    for /f "tokens=5" %%a in ('netstat -aon ^| findstr ":5000 " ^| findstr LISTENING') do taskkill /F /PID %%a >nul 2>&1
    timeout /t 3 /nobreak >nul
    goto :helper_loop
) else (
    :node_loop
    node "%~dp0src\http-server.mjs"
    echo.
    echo [守护] 桥接服务意外退出，3 秒后自动重启...
    timeout /t 3 /nobreak >nul
    goto :node_loop
)
pause
