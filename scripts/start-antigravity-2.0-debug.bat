@echo off
chcp 65001 >nul
REM ============================================================================
REM  使用固定端口 9333 启动 Antigravity 桌面端远程调试 (CDP)
REM  注意：请先彻底退出已运行的 Antigravity，否则调试参数会被忽略
REM ============================================================================
echo 正在以远程调试模式（端口 9333）启动 Antigravity...
start "" "%LOCALAPPDATA%\Programs\Antigravity\Antigravity.exe" --remote-debugging-port=9333
