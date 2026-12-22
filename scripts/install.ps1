# Antigravity Mobile — One-Line Windows Installer
# Usage (PowerShell):
#   irm https://raw.githubusercontent.com/hhsbjbsj/AntigravityMobile/main/scripts/install.ps1 | iex
# Mainland China mirror:
#   irm https://ghfast.top/https://raw.githubusercontent.com/hhsbjbsj/AntigravityMobile/main/scripts/install.ps1 | iex

$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8

$Repo = 'hhsbjbsj/AntigravityMobile'
$InstallDir = Join-Path $env:LOCALAPPDATA 'AntigravityMobile'

Write-Host ''
Write-Host '======================================================' -ForegroundColor Cyan
Write-Host '  Antigravity Mobile 移动伴侣 — Windows 一键安装脚本' -ForegroundColor Cyan
Write-Host '======================================================' -ForegroundColor Cyan
Write-Host ''

# 1. Check Node.js 18+
$nodeCmd = Get-Command node -ErrorAction SilentlyContinue
if (-not $nodeCmd) {
    Write-Host '[1/5] 未检测到 Node.js，尝试通过 winget 自动安装 Node.js LTS...' -ForegroundColor Yellow
    if (Get-Command winget -ErrorAction SilentlyContinue) {
        winget install OpenJS.NodeJS.LTS --accept-package-agreements --accept-source-agreements
        $env:Path = [System.Environment]::GetEnvironmentVariable('Path', 'Machine') + ';' + [System.Environment]::GetEnvironmentVariable('Path', 'User')
    }
    if (-not (Get-Command node -ErrorAction SilentlyContinue)) {
        Write-Host '[错误] 请先手动安装 Node.js 18+：https://nodejs.org/ 然后重新运行本脚本。' -ForegroundColor Red
        exit 1
    }
}
Write-Host "[1/5] Node.js 已就绪: $(node -v)" -ForegroundColor Green

# 2. Discover latest Release version & Windows ZIP URL
Write-Host '[2/5] 正在获取 GitHub 最新版本...' -ForegroundColor Cyan
$zipUrl = $null
$versionTag = $null
try {
    $rel = Invoke-RestMethod -Uri "https://api.github.com/repos/$Repo/releases/latest" -Headers @{ 'User-Agent' = 'AntigravityMobile-Installer' } -TimeoutSec 15
    $versionTag = $rel.tag_name
    $asset = $rel.assets | Where-Object { $_.name -like '*Windows.zip' } | Select-Object -First 1
    if ($asset) { $zipUrl = $asset.browser_download_url }
} catch {
    Write-Host '      GitHub API 访问受限，尝试解析 Releases 页面...' -ForegroundColor DarkYellow
    $resp = Invoke-WebRequest -Uri "https://github.com/$Repo/releases/latest" -UseBasicParsing -TimeoutSec 15
    if ($resp.BaseResponse.ResponseUri -and $resp.BaseResponse.ResponseUri.AbsoluteUri -match '/releases/tag/([^/?#]+)') {
        $versionTag = $Matches[1]
        $zipUrl = "https://github.com/$Repo/releases/download/$versionTag/AntigravityMobile-$versionTag-Windows.zip"
    }
}

if (-not $zipUrl) {
    Write-Host '[错误] 无法获取最新版下载链接，请手动访问：https://github.com/hhsbjbsj/AntigravityMobile/releases/latest' -ForegroundColor Red
    exit 1
}

# 3. Download Windows portable bundle (with automatic China mirror fallback)
$tmpZip = Join-Path $env:TEMP "AntigravityMobile-$versionTag-Windows.zip"
Write-Host "[3/5] 正在下载 $versionTag Windows 便携包..." -ForegroundColor Cyan
$downloaded = $false
foreach ($candidate in @($zipUrl, "https://ghfast.top/$zipUrl")) {
    try {
        Invoke-WebRequest -Uri $candidate -OutFile $tmpZip -UseBasicParsing -TimeoutSec 120
        if ((Test-Path $tmpZip) -and (Get-Item $tmpZip).Length -gt 100000) {
            $downloaded = $true
            break
        }
    } catch {
        Write-Host "      切换镜像重试..." -ForegroundColor DarkYellow
    }
}
if (-not $downloaded) {
    Write-Host '[错误] 下载失败，请检查网络连接或手动下载 Releases 压缩包。' -ForegroundColor Red
    exit 1
}

# 4. Stop old processes, extract, and install Node dependencies
Write-Host "[4/5] 正在安装到 $InstallDir ..." -ForegroundColor Cyan
Stop-Process -Name 'desktop-helper' -Force -ErrorAction SilentlyContinue
Get-NetTCPConnection -LocalPort 5000 -State Listen -ErrorAction SilentlyContinue |
    ForEach-Object { Stop-Process -Id $_.OwningProcess -Force -ErrorAction SilentlyContinue }

New-Item -ItemType Directory -Force -Path $InstallDir | Out-Null
Expand-Archive -Path $tmpZip -DestinationPath $InstallDir -Force
Remove-Item $tmpZip -Force -ErrorAction SilentlyContinue

Push-Location $InstallDir
try {
    Write-Host '      正在安装 Node 运行依赖 (npm install --omit=dev)...' -ForegroundColor Cyan
    npm install --omit=dev --no-audit --no-fund
} finally {
    Pop-Location
}

# 5. Create Desktop shortcuts (Tray silent mode + Console mode) & launch!
Write-Host '[5/5] 正在创建桌面快捷方式并启动托盘服务...' -ForegroundColor Cyan
$desktop = [Environment]::GetFolderPath('Desktop')
$wsh = New-Object -ComObject WScript.Shell

$trayVbs = Join-Path $InstallDir 'scripts\launch-tray-hidden.vbs'
$shortcut = $wsh.CreateShortcut((Join-Path $desktop 'Antigravity手机伴侣（托盘版）.lnk'))
$shortcut.TargetPath = 'wscript.exe'
$shortcut.Arguments = "//B `"$trayVbs`""
$shortcut.WorkingDirectory = $InstallDir
$shortcut.Description = 'Antigravity Mobile 移动伴侣（系统托盘无黑框版）'
$shortcut.Save()

Start-Process -FilePath 'wscript.exe' -ArgumentList "//B `"$trayVbs`"" -WorkingDirectory $InstallDir
Start-Sleep -Seconds 3
Start-Process 'http://localhost:5000/connect'

Write-Host ''
Write-Host '✅ 安装完成！Antigravity 手机伴侣已在右下角系统托盘静默运行。' -ForegroundColor Green
Write-Host '📱 已自动打开高清扫码页 (http://localhost:5000/connect)，用手机端扫码即可连接！' -ForegroundColor Green
Write-Host "📥 安卓客户端 APK 请在手机浏览器打开下载：https://github.com/$Repo/releases/latest" -ForegroundColor Cyan
Write-Host ''
