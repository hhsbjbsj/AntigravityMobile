@echo off
chcp 65001 >nul
title Antigravity Mobile — 开启开机自启（含锁屏前远程关机支持）
cd /d "%~dp0"

net session >nul 2>&1
if not errorlevel 1 goto :is_admin

echo [权限] 正在请求 Windows 管理员权限以注册开机自启计划任务...
powershell -NoProfile -Command "try { Start-Process -FilePath 'cmd.exe' -ArgumentList '/c','\"\"%~f0\"\"' -WorkingDirectory '%~dp0' -Verb RunAs -ErrorAction Stop; exit 0 } catch { exit 1 }"
exit /b 0

:is_admin
echo ===============================================================
echo   Antigravity Mobile — 正在配置双阶段开机自启与防火墙
echo ===============================================================
echo.

REM 1. Ensure Windows Firewall allows port 5000/5001/5002 across ALL profiles (Private/Tailscale + Public/LAN)
netsh advfirewall firewall show rule name="AntigravityMobile TCP 5000" >nul 2>&1 || netsh advfirewall firewall add rule name="AntigravityMobile TCP 5000" dir=in action=allow protocol=TCP localport=5000 profile=any >nul 2>&1
netsh advfirewall firewall show rule name="AntigravityMobile UDP 5001" >nul 2>&1 || netsh advfirewall firewall add rule name="AntigravityMobile UDP 5001" dir=in action=allow protocol=UDP localport=5001 profile=any >nul 2>&1
netsh advfirewall firewall show rule name="AntigravityMobile UDP 5002" >nul 2>&1 || netsh advfirewall firewall add rule name="AntigravityMobile UDP 5002" dir=in action=allow protocol=UDP localport=5002 profile=any >nul 2>&1

REM 2. Register Boot (pre-login SYSTEM) + Logon (interactive desktop) Scheduled Tasks cleanly
powershell -NoProfile -ExecutionPolicy Bypass -Command ^
  "$root = '%~dp0'.TrimEnd('\');" ^
  "$bootBat = Join-Path $root 'scripts\boot-power-bridge.bat';" ^
  "$startBat = Join-Path $root 'start.bat';" ^
  "$user = [System.Security.Principal.WindowsIdentity]::GetCurrent().Name;" ^
  "$settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -ExecutionTimeLimit ([TimeSpan]::Zero) -StartWhenAvailable;" ^
  "Unregister-ScheduledTask -TaskName 'AntigravityMobileBoot' -Confirm:$false -ErrorAction SilentlyContinue;" ^
  "Unregister-ScheduledTask -TaskName 'AntigravityMobileLogon' -Confirm:$false -ErrorAction SilentlyContinue;" ^
  "$bootAction = New-ScheduledTaskAction -Execute 'cmd.exe' -Argument ('/c \"' + $bootBat + '\"') -WorkingDirectory $root;" ^
  "$bootTrigger = New-ScheduledTaskTrigger -AtStartup;" ^
  "$bootPrincipal = New-ScheduledTaskPrincipal -UserId 'SYSTEM' -LogonType ServiceAccount -RunLevel Highest;" ^
  "Register-ScheduledTask -TaskName 'AntigravityMobileBoot' -Action $bootAction -Trigger $bootTrigger -Principal $bootPrincipal -Settings $settings -Force | Out-Null;" ^
  "$logonAction = New-ScheduledTaskAction -Execute 'cmd.exe' -Argument ('/c \"' + $startBat + '\"') -WorkingDirectory $root;" ^
  "$logonTrigger = New-ScheduledTaskTrigger -AtLogOn -User $user;" ^
  "$logonPrincipal = New-ScheduledTaskPrincipal -UserId $user -LogonType Interactive -RunLevel Highest;" ^
  "Register-ScheduledTask -TaskName 'AntigravityMobileLogon' -Action $logonAction -Trigger $logonTrigger -Principal $logonPrincipal -Settings $settings -Force | Out-Null;" ^
  "Write-Host '✅ 已成功注册两阶段开机自启任务：' -ForegroundColor Green;" ^
  "Write-Host '  1) AntigravityMobileBoot  — WoL 通电开机即启（未登录锁屏界面也可直接远程关机/重启/睡眠）' -ForegroundColor Cyan;" ^
  "Write-Host '  2) AntigravityMobileLogon — 登录进入桌面后自动无感接管全套桌面引擎与控屏服务（免弹 UAC）' -ForegroundColor Cyan;"

echo.
echo 如需随时取消开机自启，双击同目录的「关闭开机自启.bat」即可。
echo.
pause
