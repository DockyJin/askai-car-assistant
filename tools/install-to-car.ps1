# 问问助手：图形界面安装工具
# 你在表格里填 API Key，它只在你的电脑和车机之间传递：不显示、不写入任何文件、不经过任何服务器。
# 升级时 Key 可以留空：覆盖安装会保留车机上原来的设置、记忆和备忘录。

Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing
[System.Windows.Forms.Application]::EnableVisualStyles()

$root = Split-Path -Parent $MyInvocation.MyCommand.Path
# adb：优先用本文件夹里的 platform-tools，其次用系统 PATH 里的
$adb = Join-Path $root 'platform-tools\adb.exe'
if (-not (Test-Path $adb)) {
    $found = Get-Command adb.exe -ErrorAction SilentlyContinue
    if ($found) { $adb = $found.Source }
}
# 安装包：优先用本文件夹里的 AskAI.apk，其次用刚编译出来的
$apk = Join-Path $root 'AskAI.apk'
if (-not (Test-Path $apk)) { $apk = Join-Path $root '..\app\build\outputs\apk\release\app-release.apk' }
$script:startedServer = $false
$script:connectedIp = $null
$pkg = 'com.cheji.askai'

function Invoke-Adb([string[]]$adbArgs) {
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $adb
    $psi.Arguments = ($adbArgs | ForEach-Object { if ($_ -match '\s') { '"' + $_ + '"' } else { $_ } }) -join ' '
    $psi.UseShellExecute = $false
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.CreateNoWindow = $true
    $p = [System.Diagnostics.Process]::Start($psi)
    $errTask = $p.StandardError.ReadToEndAsync()
    $out = $p.StandardOutput.ReadToEnd()
    $p.WaitForExit()
    [pscustomobject]@{ Code = $p.ExitCode; Out = ($out + $errTask.Result).Trim() }
}

function Get-AdbDevices {
    (Invoke-Adb @('devices')).Out -split "`r?`n" | Select-Object -Skip 1 |
        Where-Object { $_ -match "`tdevice$" } |
        ForEach-Object { ($_ -split "`t")[0] }
}

# ---------------- 界面 ----------------
$font = New-Object System.Drawing.Font('Microsoft YaHei UI', 11)
$form = New-Object System.Windows.Forms.Form
$form.Text = '问问助手 · 安装到车机'
$form.Font = $font
$form.ClientSize = New-Object System.Drawing.Size(560, 520)
$form.FormBorderStyle = 'FixedDialog'
$form.MaximizeBox = $false
$form.StartPosition = 'CenterScreen'

function Add-Label([string]$text, [int]$y) {
    $l = New-Object System.Windows.Forms.Label
    $l.Text = $text
    $l.Location = New-Object System.Drawing.Point(20, $y)
    $l.Size = New-Object System.Drawing.Size(520, 24)
    $form.Controls.Add($l)
}
function Add-Box([int]$y) {
    $t = New-Object System.Windows.Forms.TextBox
    $t.Location = New-Object System.Drawing.Point(20, $y)
    $t.Size = New-Object System.Drawing.Size(520, 30)
    $form.Controls.Add($t)
    return $t
}

Add-Label 'API Key（升级时可留空，保留车机上原来的 Key）' 16
$tbKey = Add-Box 42
$tbKey.UseSystemPasswordChar = $true

$cbShow = New-Object System.Windows.Forms.CheckBox
$cbShow.Text = '显示 Key'
$cbShow.Location = New-Object System.Drawing.Point(20, 76)
$cbShow.Size = New-Object System.Drawing.Size(200, 26)
$cbShow.Add_CheckedChanged({ $tbKey.UseSystemPasswordChar = -not $cbShow.Checked })
$form.Controls.Add($cbShow)

Add-Label '业务空间 ID（可选，新版千问AI平台不用填，留空即可）' 110
$tbWs = Add-Box 136

Add-Label '车机 IP 地址（车机 Wi-Fi 详情里看；用 USB 连接的话留空）' 178
$tbIp = Add-Box 204

$btn = New-Object System.Windows.Forms.Button
$btn.Text = '安装 / 升级到 2.0'
$btn.Location = New-Object System.Drawing.Point(20, 250)
$btn.Size = New-Object System.Drawing.Size(520, 44)
$form.Controls.Add($btn)
$form.AcceptButton = $btn

$log = New-Object System.Windows.Forms.TextBox
$log.Multiline = $true
$log.ReadOnly = $true
$log.ScrollBars = 'Vertical'
$log.Location = New-Object System.Drawing.Point(20, 310)
$log.Size = New-Object System.Drawing.Size(520, 190)
$form.Controls.Add($log)

function Write-Log([string]$msg) {
    $log.AppendText($msg + "`r`n")
    [System.Windows.Forms.Application]::DoEvents()
}

function Show-Error([string]$msg) {
    Write-Log ('✗ ' + $msg)
    [void][System.Windows.Forms.MessageBox]::Show($msg, '问问助手', 'OK', 'Warning')
}

function Start-Install {
    $key = $tbKey.Text.Trim()
    $ws = $tbWs.Text.Trim()
    $ip = $tbIp.Text.Trim()

    if ($key -and $key -notmatch '^sk-[A-Za-z0-9._-]+$') { Show-Error 'API Key 格式不对：应以 sk- 开头。请在千问AI平台重新复制完整的 Key。'; return }
    if ($ws -and $ws -notmatch '^[A-Za-z0-9_-]+$') { Show-Error '业务空间 ID 格式不对，不确定的话留空即可。'; return }
    if ($ip -and $ip -notmatch '^[0-9.]+(:[0-9]+)?$') { Show-Error '车机 IP 地址格式不对。'; return }
    if (-not (Test-Path $adb)) { Show-Error "找不到 adb：请把 Android platform-tools 解压到 $root"; return }
    if (-not (Test-Path $apk)) { Show-Error "找不到安装包：请先编译（gradlew assembleRelease）"; return }

    Write-Log '正在连接车机…'
    # 记下 adb 服务是不是本工具启动的；关闭窗口时只停掉自己启动的，不影响其他程序
    $busy = $null
    try { $busy = Get-NetTCPConnection -LocalPort 5037 -State Listen -ErrorAction Stop } catch {}
    if (-not $busy) { $script:startedServer = $true }
    [void](Invoke-Adb @('start-server'))
    if ($ip) {
        if ($ip -notmatch ':') { $ip = "${ip}:5555" }
        Write-Log (Invoke-Adb @('connect', $ip)).Out
        $script:connectedIp = $ip
        Start-Sleep -Seconds 2
    }
    $devices = @(Get-AdbDevices)
    if ($ip) {
        if ($devices -notcontains $ip) { Show-Error '连不上车机：请确认车机已开启 ADB 调试，并且和电脑在同一个网络。'; return }
        $serial = $ip
    } else {
        if ($devices.Count -eq 0) { Show-Error '没有检测到 USB 连接的车机。用 Wi-Fi 连接的话，请填写车机 IP 地址。'; return }
        if ($devices.Count -gt 1) { Show-Error ('检测到多台设备：' + ($devices -join '，') + '。请填写车机 IP 地址。'); return }
        $serial = $devices[0]
    }
    Write-Log "✓ 已连接：$serial"

    Write-Log '正在安装问问助手…'
    $r = Invoke-Adb @('-s', $serial, 'install', '-r', $apk)
    if ($r.Code -ne 0 -or $r.Out -notmatch 'Success') { Write-Log $r.Out; Show-Error '安装失败，原因见窗口里的日志。'; return }
    [void](Invoke-Adb @('-s', $serial, 'shell', 'pm', 'grant', $pkg, 'android.permission.RECORD_AUDIO'))
    Write-Log '✓ 安装完成，已授予麦克风权限'
    $ver = (Invoke-Adb @('-s', $serial, 'shell', 'dumpsys', 'package', $pkg)).Out -split "`r?`n" | Where-Object { $_ -match 'versionName=' } | Select-Object -First 1
    if ($ver) { Write-Log ('  车机上的版本：' + $ver.Trim()) }

    if (-not $key) {
        Write-Log '✓ 完成！没有填 Key，车机上原来的设置都保留着。'
        Write-Log '双击方控键打开问问助手，就能试用 2.0。'
        [void][System.Windows.Forms.MessageBox]::Show('升级完成！双击方控键就能使用。', '问问助手')
        return
    }

    Write-Log '正在把 Key 填进车机上的问问助手…'
    $amArgs = @('-s', $serial, 'shell', 'am', 'start', '-n', "$pkg/.SettingsActivity", '--es', 'api_key', $key)
    if ($ws) { $amArgs += @('--es', 'workspace_id', $ws) }
    $r = Invoke-Adb $amArgs
    $amArgs = $null
    $key = $null
    $tbKey.Text = ''
    if ($r.Code -ne 0 -or $r.Out -match 'Error') { Show-Error '打开设置页失败，可以在车机上手动打开问问助手的设置页填写 Key。'; return }

    Write-Log '✓ 完成！'
    Write-Log '车机上已经打开设置页，Key 已经填好了。'
    Write-Log '在车机上点一下“保存并试一下”，就能开始提问。'
    Write-Log '方控用法：双击打开 / 对话中双击打断 / 还没开口时双击关闭。'
    [void][System.Windows.Forms.MessageBox]::Show('完成！请在车机上点“保存并试一下”。', '问问助手')
}

$btn.Add_Click({
    $btn.Enabled = $false
    try { Start-Install } catch { Show-Error ('出错了：' + $_.Exception.Message) } finally { $btn.Enabled = $true }
})

# 关闭窗口时：断开本工具连的车机；只有 adb 服务是本工具启动的才停掉它
$form.Add_FormClosed({
    if (-not (Test-Path $adb)) { return }
    if ($script:connectedIp) { [void](Invoke-Adb @('disconnect', $script:connectedIp)) }
    if ($script:startedServer) { [void](Invoke-Adb @('kill-server')) }
})

[void]$form.ShowDialog()
