@echo off
chcp 65001 >nul
title Antigravity Mobile — 关闭开机自启
cd /d "%~dp0"

net session >nul 2>&1
if not errorlevel 1 goto :is_admin

echo [权限] 正在请求 Windows 管理员权限以移除开机自启任务...
powershell -NoProfile -Command "try { Start-Process -FilePath 'cmd.exe' -ArgumentList '/c','\"\"%~f0\"\"' -WorkingDirectory '%~dp0' -Verb RunAs -ErrorAction Stop; exit 0 } catch { exit 1 }"
exit /b 0

:is_admin
schtasks /End /TN "AntigravityMobileBoot" >nul 2>&1
schtasks /Delete /TN "AntigravityMobileBoot" /F >nul 2>&1
schtasks /Delete /TN "AntigravityMobileLogon" /F >nul 2>&1
echo.
echo ✅ 已彻底关闭并移除 Antigravity Mobile 开机自启任务！
echo.
pause
