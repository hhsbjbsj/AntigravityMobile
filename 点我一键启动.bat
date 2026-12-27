@echo off
chcp 65001 >nul
REM 一键启动脚本版服务（自动请求管理员权限以解锁游戏与高权限窗口操控）
call "%~dp0start.bat"
