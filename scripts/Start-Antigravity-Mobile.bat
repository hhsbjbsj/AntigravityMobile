@echo off
chcp 65001 >nul
REM Delegate legacy scripts\Start-Antigravity-Mobile.bat to the unified root start.bat
call "%~dp0..\start.bat"
