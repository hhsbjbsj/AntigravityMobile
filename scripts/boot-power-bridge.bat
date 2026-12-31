@echo off
chcp 65001 >nul
REM Pre-login boot bridge (Session 0): starts port 5000 right after WoL power-on
REM even BEFORE Windows user login, so phone can remotely shut down / reboot / sleep immediately!
REM Automatically handed off to full start.bat (desktop-helper + Node) once user logs in.
cd /d "%~dp0.."
set MOBILE_SKIP_AUTH_PROMPT=1
set MOBILE_NO_HELPER=1
set MOBILE_BOOT_SERVICE=1

set "NODE_EXE=node"
where node >nul 2>&1
if errorlevel 1 (
    if exist "C:\Program Files\nodejs\node.exe" (
        set "NODE_EXE=C:\Program Files\nodejs\node.exe"
    ) else (
        exit /b 1
    )
)

"%NODE_EXE%" "%~dp0..\src\http-server.mjs"
