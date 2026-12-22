# Antigravity Mobile — Windows System Tray Host (Zero Black Window!)
# Launches desktop-helper.exe + Node bridge silently in the background and provides
# a Windows system tray icon with QR Connect, Admin, Restart, Auto-Start, and Exit.

param(
    [string]$ProjectDir = (Split-Path -Parent $PSScriptRoot)
)

Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing

$ErrorActionPreference = 'SilentlyContinue'
$env:MOBILE_SKIP_AUTH_PROMPT = '1'
Set-Location $ProjectDir

# Single-instance mutex so double-clicking twice doesn't spawn duplicate tray icons
$createdNew = $false
$mutex = New-Object System.Threading.Mutex($true, 'Global\AntigravityMobileTrayMutex', [ref]$createdNew)
if (-not $createdNew) {
    Start-Process 'http://localhost:5000/connect'
    exit 0
}

# Ensure Node.js and node_modules exist
if (-not (Get-Command node -ErrorAction SilentlyContinue)) {
    [System.Windows.Forms.MessageBox]::Show(
        "未检测到 Node.js，请先安装 Node.js 18+ (https://nodejs.org/) 后重试。",
        "Antigravity Mobile",
        [System.Windows.Forms.MessageBoxButtons]::OK,
        [System.Windows.Forms.MessageBoxIcon]::Warning
    ) | Out-Null
    exit 1
}

if (-not (Test-Path (Join-Path $ProjectDir 'node_modules'))) {
    $npmProc = Start-Process -FilePath 'cmd.exe' -ArgumentList '/c', 'npm install --omit=dev' -WorkingDirectory $ProjectDir -Wait -WindowStyle Hidden -PassThru
    if ($npmProc.ExitCode -ne 0) {
        [System.Windows.Forms.MessageBox]::Show(
            "首次自动安装 Node 依赖失败，请检查网络连接后重试。",
            "Antigravity Mobile",
            [System.Windows.Forms.MessageBoxButtons]::OK,
            [System.Windows.Forms.MessageBoxIcon]::Error
        ) | Out-Null
        exit 1
    }
}

$script:HelperProc = $null
$script:NodeProc = $null

function Stop-BridgeServices {
    if ($script:HelperProc -and -not $script:HelperProc.HasExited) {
        Stop-Process -Id $script:HelperProc.Id -Force -ErrorAction SilentlyContinue
    }
    if ($script:NodeProc -and -not $script:NodeProc.HasExited) {
        Stop-Process -Id $script:NodeProc.Id -Force -ErrorAction SilentlyContinue
    }
    Stop-Process -Name 'desktop-helper' -Force -ErrorAction SilentlyContinue
    Get-NetTCPConnection -LocalPort 5000 -State Listen -ErrorAction SilentlyContinue |
        ForEach-Object { Stop-Process -Id $_.OwningProcess -Force -ErrorAction SilentlyContinue }
    $script:HelperProc = $null
    $script:NodeProc = $null
}

function Start-BridgeServices {
    Stop-BridgeServices

    # Auto-launch Antigravity with CDP port 9333 only if not already running (never kills active sessions)
    if (-not (Get-Process -Name 'Antigravity' -ErrorAction SilentlyContinue)) {
        $agExe = Join-Path $env:LOCALAPPDATA 'Programs\Antigravity\Antigravity.exe'
        if (Test-Path $agExe) {
            Start-Process -FilePath $agExe -ArgumentList '--remote-debugging-port=9333'
        }
    }

    $helperExe = Join-Path $ProjectDir 'rust-helper\target\release\desktop-helper.exe'
    if (Test-Path $helperExe) {
        $psi = New-Object System.Diagnostics.ProcessStartInfo
        $psi.FileName = $helperExe
        $psi.WorkingDirectory = $ProjectDir
        $psi.UseShellExecute = $false
        $psi.CreateNoWindow = $true
        $psi.WindowStyle = [System.Diagnostics.ProcessWindowStyle]::Hidden
        $psi.EnvironmentVariables['MOBILE_SKIP_AUTH_PROMPT'] = '1'
        $script:HelperProc = [System.Diagnostics.Process]::Start($psi)
    } else {
        $psi = New-Object System.Diagnostics.ProcessStartInfo
        $psi.FileName = 'node.exe'
        $psi.Arguments = 'src\http-server.mjs'
        $psi.WorkingDirectory = $ProjectDir
        $psi.UseShellExecute = $false
        $psi.CreateNoWindow = $true
        $psi.WindowStyle = [System.Diagnostics.ProcessWindowStyle]::Hidden
        $psi.EnvironmentVariables['MOBILE_SKIP_AUTH_PROMPT'] = '1'
        $script:NodeProc = [System.Diagnostics.Process]::Start($psi)
    }
}

# Registry Auto-Start helper
$runKeyPath = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Run'
$runValueName = 'AntigravityMobileTray'
$trayBatPath = Join-Path $ProjectDir 'start-tray.bat'

function Test-AutoStart {
    $val = (Get-ItemProperty -Path $runKeyPath -Name $runValueName -ErrorAction SilentlyContinue).$runValueName
    return -not [string]::IsNullOrWhiteSpace($val)
}

function Set-AutoStart([bool]$enable) {
    if ($enable) {
        $cmd = "wscript.exe //B `"$(Join-Path $ProjectDir 'scripts\launch-tray-hidden.vbs')`""
        Set-ItemProperty -Path $runKeyPath -Name $runValueName -Value $cmd
    } else {
        Remove-ItemProperty -Path $runKeyPath -Name $runValueName -ErrorAction SilentlyContinue
    }
}

# Build a crisp custom vector-drawn tray icon (blue rounded circle + white 'A')
$bmp = New-Object System.Drawing.Bitmap(32, 32)
$g = [System.Drawing.Graphics]::FromImage($bmp)
$g.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::AntiAlias
$g.Clear([System.Drawing.Color]::Transparent)
$bgBrush = New-Object System.Drawing.SolidBrush([System.Drawing.Color]::FromArgb(255, 59, 130, 246))
$g.FillEllipse($bgBrush, 2, 2, 28, 28)
$font = New-Object System.Drawing.Font('Segoe UI', 15, [System.Drawing.FontStyle]::Bold)
$sf = New-Object System.Drawing.StringFormat
$sf.Alignment = [System.Drawing.StringAlignment]::Center
$sf.LineAlignment = [System.Drawing.StringAlignment]::Center
$g.DrawString('A', $font, [System.Drawing.Brushes]::White, (New-Object System.Drawing.RectangleF(0, 1, 32, 31)), $sf)
$g.Dispose()
$iconHandle = $bmp.GetHicon()
$trayIconObj = [System.Drawing.Icon]::FromHandle($iconHandle)

$tray = New-Object System.Windows.Forms.NotifyIcon
$tray.Icon = $trayIconObj
$tray.Text = 'Antigravity Mobile 移动伴侣（运行中）'
$tray.Visible = $true

$menu = New-Object System.Windows.Forms.ContextMenuStrip

$itemQr = $menu.Items.Add('📱 打开扫码连接页 (localhost:5000/connect)')
$itemQr.Add_Click({ Start-Process 'http://localhost:5000/connect' })

$itemAdmin = $menu.Items.Add('⚙️ 打开本机管理后台')
$itemAdmin.Add_Click({ Start-Process 'http://localhost:5000/admin' })

$menu.Items.Add('-') | Out-Null

$itemRestart = $menu.Items.Add('🔄 重启桥接与双屏助手')
$itemRestart.Add_Click({
    Start-BridgeServices
    $tray.ShowBalloonTip(2500, 'Antigravity Mobile', '桥接与双屏助手已重启。', [System.Windows.Forms.ToolTipIcon]::Info)
})

$itemAutoStart = $menu.Items.Add('🚀 开机自动启动（托盘静默运行）')
$itemAutoStart.CheckOnClick = $true
$itemAutoStart.Checked = (Test-AutoStart)
$itemAutoStart.Add_Click({
    Set-AutoStart $itemAutoStart.Checked
})

$menu.Items.Add('-') | Out-Null

$itemExit = $menu.Items.Add('❌ 退出 Antigravity 手机伴侣')
$itemExit.Add_Click({
    $tray.Visible = $false
    Stop-BridgeServices
    $tray.Dispose()
    [System.Windows.Forms.Application]::Exit()
})

$tray.ContextMenuStrip = $menu
$tray.Add_DoubleClick({ Start-Process 'http://localhost:5000/connect' })

# Boot services right away
Start-BridgeServices
$tray.ShowBalloonTip(3500, 'Antigravity Mobile 已在托盘运行', '双击托盘图标可打开扫码连接页，右键可重启或设置开机自启。', [System.Windows.Forms.ToolTipIcon]::Info)

[System.Windows.Forms.Application]::Run()
$mutex.ReleaseMutex()
$mutex.Dispose()
