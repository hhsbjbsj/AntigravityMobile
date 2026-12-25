# Antigravity Mobile — Windows System Tray Host (Zero Black Window + Standard UAC Elevation)
# Launches desktop-helper.exe + Node bridge silently in the background and provides
# a Windows system tray icon with QR Connect, Admin, Elevation Toggle, Restart, Auto-Start, and Exit.

param(
    [string]$ProjectDir = (Split-Path -Parent $PSScriptRoot),
    [switch]$NoElevate
)

Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing

$ErrorActionPreference = 'SilentlyContinue'
$env:MOBILE_SKIP_AUTH_PROMPT = '1'
Set-Location $ProjectDir

$script:LogFile = Join-Path $ProjectDir 'data\tray.log'
function Write-TrayLog([string]$msg) {
    try {
        $dir = Split-Path -Parent $script:LogFile
        if (-not (Test-Path $dir)) { New-Item -ItemType Directory -Path $dir -Force | Out-Null }
        $ts = (Get-Date).ToString('yyyy-MM-dd HH:mm:ss')
        Add-Content -Path $script:LogFile -Value "[$ts] $msg" -Encoding UTF8
    } catch {}
}

function Test-IsAdmin {
    $id = [Security.Principal.WindowsIdentity]::GetCurrent()
    $p = New-Object Security.Principal.WindowsPrincipal($id)
    return $p.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
}

function Ensure-AntigravityRunning {
    # Launch Antigravity with CDP port 9333 only if not already running (never kills active sessions).
    # Doing this BEFORE elevation keeps Antigravity itself running as the normal user.
    if (-not (Get-Process -Name 'Antigravity' -ErrorAction SilentlyContinue)) {
        $agExe = Join-Path $env:LOCALAPPDATA 'Programs\Antigravity\Antigravity.exe'
        if (Test-Path $agExe) {
            Start-Process -FilePath $agExe -ArgumentList '--remote-debugging-port=9333'
        }
    }
}

function Test-Port5000Listening {
    $c = Get-NetTCPConnection -LocalPort 5000 -State Listen -ErrorAction SilentlyContinue
    return ($null -ne $c)
}

$script:IsAdmin = Test-IsAdmin
Write-TrayLog "Starting tray-launcher (IsAdmin=$($script:IsAdmin), NoElevate=$NoElevate, ProjectDir=$ProjectDir)"

# Request standard Windows UAC elevation on manual launch so desktop-helper.exe can control
# Administrator-elevated windows (e.g. game launchers like miHoYo Launcher, Task Manager, installers).
# If the user declines UAC or -NoElevate is passed (e.g. logon auto-start), gracefully run in standard mode.
if (-not $script:IsAdmin -and -not $NoElevate) {
    Ensure-AntigravityRunning
    $argStr = "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File `"$PSCommandPath`" -ProjectDir `"$ProjectDir`" -NoElevate"
    try {
        Write-TrayLog "Requesting UAC elevation..."
        Start-Process -FilePath 'powershell.exe' -ArgumentList $argStr -Verb RunAs -WindowStyle Hidden -ErrorAction Stop | Out-Null
        exit 0
    } catch {
        Write-TrayLog "UAC declined or unavailable ($($_.Exception.Message)); continuing in standard mode."
    }
}

# Single-instance mutex (Local\ works across same-session elevated & standard launches safely)
$createdNew = $false
$mutex = $null
try {
    $mutex = New-Object System.Threading.Mutex($true, 'Local\AntigravityMobileTrayMutex', [ref]$createdNew)
} catch {
    # Another elevated instance holds the mutex — check if port 5000 is actually up
    $createdNew = $false
}
if (-not $createdNew) {
    if (Test-Port5000Listening) {
        Write-TrayLog "Already running and port 5000 is listening; opening /connect."
        Start-Process 'http://localhost:5000/connect'
        exit 0
    }
    Write-TrayLog "Mutex busy but port 5000 not listening — continuing to recover service."
}

# Ensure Node.js and node_modules exist
if (-not (Get-Command node -ErrorAction SilentlyContinue)) {
    Write-TrayLog "ERROR: node not found in PATH"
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
        Write-TrayLog "ERROR: npm install failed with exit code $($npmProc.ExitCode)"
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
    Get-CimInstance Win32_Process -Filter "Name='ffmpeg.exe'" -ErrorAction SilentlyContinue |
        Where-Object { $_.CommandLine -match 'ddagrab' } |
        ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
    Get-NetTCPConnection -LocalPort 5000 -State Listen -ErrorAction SilentlyContinue |
        ForEach-Object { Stop-Process -Id $_.OwningProcess -Force -ErrorAction SilentlyContinue }
    $script:HelperProc = $null
    $script:NodeProc = $null
}

function Start-NodeFallback {
    $nodeCmd = (Get-Command node -ErrorAction SilentlyContinue).Source
    if (-not $nodeCmd) { $nodeCmd = 'node.exe' }
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $nodeCmd
    $psi.Arguments = 'src\http-server.mjs'
    $psi.WorkingDirectory = $ProjectDir
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true
    $psi.WindowStyle = [System.Diagnostics.ProcessWindowStyle]::Hidden
    $psi.EnvironmentVariables['MOBILE_SKIP_AUTH_PROMPT'] = '1'
    $script:NodeProc = [System.Diagnostics.Process]::Start($psi)
    Write-TrayLog "Started Node bridge directly (PID=$($script:NodeProc.Id))"
}

function Start-BridgeServices {
    Stop-BridgeServices
    Ensure-AntigravityRunning

    if ($script:IsAdmin) {
        try {
            $fwRules = @(
                @{ Name = 'AntigravityMobile TCP 5000'; Proto = 'TCP'; Port = '5000' },
                @{ Name = 'AntigravityMobile UDP 5001'; Proto = 'UDP'; Port = '5001' },
                @{ Name = 'AntigravityMobile UDP 5002'; Proto = 'UDP'; Port = '5002' }
            )
            foreach ($r in $fwRules) {
                $null = netsh advfirewall firewall show rule name="$($r.Name)" 2>$null
                if ($LASTEXITCODE -ne 0) {
                    netsh advfirewall firewall add rule name="$($r.Name)" dir=in action=allow protocol=$($r.Proto) localport=$($r.Port) profile=any | Out-Null
                }
            }
        } catch {}
    }

    $helperExe = Join-Path $ProjectDir 'rust-helper\target\release\desktop-helper.exe'
    $stagedHelper = Join-Path $ProjectDir 'rust-helper\target\release\desktop-helper.new.exe'
    if (Test-Path $stagedHelper) {
        Start-Sleep -Milliseconds 300
        try {
            Move-Item -Path $stagedHelper -Destination $helperExe -Force -ErrorAction Stop
            Write-TrayLog "Hot-swapped staged desktop-helper.new.exe -> desktop-helper.exe"
        } catch {
            Write-TrayLog "Failed to hot-swap staged desktop-helper.new.exe: $($_.Exception.Message)"
        }
    }
    if (Test-Path $helperExe) {
        $psi = New-Object System.Diagnostics.ProcessStartInfo
        $psi.FileName = $helperExe
        $psi.WorkingDirectory = $ProjectDir
        $psi.UseShellExecute = $false
        $psi.CreateNoWindow = $true
        $psi.WindowStyle = [System.Diagnostics.ProcessWindowStyle]::Hidden
        $psi.EnvironmentVariables['MOBILE_SKIP_AUTH_PROMPT'] = '1'
        $psi.EnvironmentVariables['MOBILE_NO_WINDOW'] = '1'
        $script:HelperProc = [System.Diagnostics.Process]::Start($psi)
        Write-TrayLog "Started desktop-helper.exe (PID=$($script:HelperProc.Id), IsAdmin=$($script:IsAdmin))"

        # Wait up to 4 seconds for desktop-helper's supervisor to bring up port 5000; fallback to direct Node if needed
        $ready = $false
        for ($i = 0; $i -lt 8; $i++) {
            Start-Sleep -Milliseconds 500
            if (Test-Port5000Listening) { $ready = $true; break }
        }
        if (-not $ready) {
            $helperNote = if ($script:HelperProc.HasExited) { "desktop-helper exited early (code=$($script:HelperProc.ExitCode))" } else { "port 5000 timeout" }
            Write-TrayLog "Fallback triggered ($helperNote); launching Node bridge directly."
            Start-NodeFallback
            if ($script:HelperProc.HasExited -and $tray) {
                $tray.ShowBalloonTip(5000, '桌面助手启动异常（仅窗口预览）', 'desktop-helper.exe 未能启动（可能被杀毒软件拦截），请在安全中心放行后右键托盘重启。', [System.Windows.Forms.ToolTipIcon]::Warning)
            }
        } else {
            Write-TrayLog "Port 5000 confirmed listening."
        }
    } else {
        Start-NodeFallback
    }
}

# Registry Auto-Start helper (passes -NoElevate so Windows logon isn't interrupted by UAC)
$runKeyPath = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Run'
$runValueName = 'AntigravityMobileTray'

function Test-AutoStart {
    $val = (Get-ItemProperty -Path $runKeyPath -Name $runValueName -ErrorAction SilentlyContinue).$runValueName
    return -not [string]::IsNullOrWhiteSpace($val)
}

function Set-AutoStart([bool]$enable) {
    if ($enable) {
        $cmd = "wscript.exe //B `"$(Join-Path $ProjectDir 'scripts\launch-tray-hidden.vbs')`" -NoElevate"
        Set-ItemProperty -Path $runKeyPath -Name $runValueName -Value $cmd
    } else {
        Remove-ItemProperty -Path $runKeyPath -Name $runValueName -ErrorAction SilentlyContinue
    }
}

# Build a crisp custom vector-drawn tray icon (blue rounded circle + white 'A'; green dot when Admin)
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
if ($script:IsAdmin) {
    $dotBrush = New-Object System.Drawing.SolidBrush([System.Drawing.Color]::FromArgb(255, 34, 197, 94))
    $g.FillEllipse($dotBrush, 21, 21, 9, 9)
}
$g.Dispose()
$iconHandle = $bmp.GetHicon()
$trayIconObj = [System.Drawing.Icon]::FromHandle($iconHandle)

$tray = New-Object System.Windows.Forms.NotifyIcon
$tray.Icon = $trayIconObj
if ($script:IsAdmin) {
    $tray.Text = 'Antigravity 手机伴侣（管理员全权限模式）'
} else {
    $tray.Text = 'Antigravity 手机伴侣（普通权限模式）'
}
$tray.Visible = $true

$menu = New-Object System.Windows.Forms.ContextMenuStrip

$itemQr = $menu.Items.Add('📱 打开扫码连接页 (localhost:5000/connect)')
$itemQr.Add_Click({ Start-Process 'http://localhost:5000/connect' })

$itemAdmin = $menu.Items.Add('⚙️ 打开本机管理后台')
$itemAdmin.Add_Click({ Start-Process 'http://localhost:5000/admin' })

$menu.Items.Add('-') | Out-Null

if ($script:IsAdmin) {
    $itemPriv = $menu.Items.Add('🛡️ 管理员操控模式：已开启（支持高权限窗口）')
    $itemPriv.Enabled = $false
} else {
    $itemPriv = $menu.Items.Add('🛡️ 提权为管理员模式（解锁米哈游启动器等窗口）')
    $itemPriv.Add_Click({
        $argStr = "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File `"$PSCommandPath`" -ProjectDir `"$ProjectDir`" -NoElevate"
        try {
            $tray.Visible = $false
            Stop-BridgeServices
            if ($mutex) {
                try { $mutex.ReleaseMutex() } catch {}
                try { $mutex.Dispose() } catch {}
                $mutex = $null
            }
            Start-Process -FilePath 'powershell.exe' -ArgumentList $argStr -Verb RunAs -WindowStyle Hidden -ErrorAction Stop | Out-Null
            $tray.Dispose()
            [System.Windows.Forms.Application]::Exit()
        } catch {
            $tray.Visible = $true
            Start-BridgeServices
            $tray.ShowBalloonTip(2500, 'Antigravity Mobile', '已取消提权，继续以普通权限运行。', [System.Windows.Forms.ToolTipIcon]::Info)
        }
    })
}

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
if ($script:IsAdmin) {
    $tray.ShowBalloonTip(3500, 'Antigravity 手机伴侣已运行（管理员模式）', '已开启高权限远程操控，可正常点击与拖拽游戏启动器/任务管理器等窗口。', [System.Windows.Forms.ToolTipIcon]::Info)
} else {
    $tray.ShowBalloonTip(3500, 'Antigravity 手机伴侣已运行（普通权限）', '如需操控米哈游启动器或任务管理器等管理员窗口，请右键托盘图标点击「提权为管理员模式」。', [System.Windows.Forms.ToolTipIcon]::Info)
}

[System.Windows.Forms.Application]::Run()
if ($mutex) {
    try { $mutex.ReleaseMutex() } catch {}
    try { $mutex.Dispose() } catch {}
}
