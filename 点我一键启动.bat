@echo off
chcp 65001 >nul
REM 傻瓜式一键启动：静默驻留托盘（自动请求管理员权限以解锁所有窗口）+ 自动弹出扫码连接页
wscript.exe //B "%~dp0scripts\launch-tray-hidden.vbs"
timeout /t 4 /nobreak >nul
start "" "http://localhost:5000/connect"
