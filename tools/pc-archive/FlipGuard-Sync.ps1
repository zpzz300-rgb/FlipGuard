<#
  FlipGuard sync: when the phone is plugged into this PC by cable, copies its new recordings
  (and face shots) to a folder on the PC, filed by camera and date:

      <Dest>\<camera>\2026\12\09\FLIP_SURV_20261209_225711.mp4

  <Dest> can be any folder: the PC disk, the WD Cloud Home folder, or the Google Drive folder
  (G:\My Drive\FlipGuard): whatever syncs that folder then takes the videos up by itself.

  Run once by hand to try it; Install-FlipGuardSync.ps1 runs it every 2 minutes, hidden.

      .\FlipGuard-Sync.ps1 [-Dest D:\FlipGuard\Videos] [-CopyTo "G:\My Drive\FlipGuard"]
                           [-WiFi] [-DeleteFromPhoneAfterDays 0] [-MinFreeGB 30]

  -Dest      main folder (remembered after the first run)
  -CopyTo    a second folder that gets a copy of each video (remembered; "" turns it off)
  -WiFi      also sync over wireless debugging, not only by cable (remembered)
  -DeleteFromPhoneAfterDays N  delete a recording from the phone once it is safe on the PC
             and older than N days (0 = never delete; remembered)
  -MinFreeGB keep at least this much free on the PC disk: the oldest synced days are removed
             from <Dest> first (never anything else)

  Needs USB debugging allowed for this PC (it already is if wireless debugging was paired).
  Works with Windows PowerShell 5.1 and PowerShell 7.
#>
param(
    [string]$Dest,
    [string]$CopyTo,
    [switch]$WiFi,
    [switch]$NoWiFi,
    [int]$DeleteFromPhoneAfterDays = -1,
    [int]$MinFreeGB = 0,
    [int]$Max = 0   # for testing: copy at most this many (smallest) files
)

$ErrorActionPreference = 'Stop'
$cfgDir = Join-Path $env:APPDATA 'FlipGuard'
$cfgPath = Join-Path $cfgDir 'sync.json'
New-Item -ItemType Directory -Force -Path $cfgDir | Out-Null

# One run at a time (the task fires every 2 minutes; a first sync can take an hour).
$lockPath = Join-Path $cfgDir 'sync.lock'
try {
    $lock = [System.IO.File]::Open($lockPath, 'OpenOrCreate', 'ReadWrite', 'None')
} catch {
    exit 0
}

$cfg = @{ dest = 'D:\FlipGuard\Videos'; copyTo = ''; wifi = $false; deleteDays = 0; minFreeGB = 30; wireless = @(); got = @{} }
if (Test-Path $cfgPath) {
    $j = Get-Content $cfgPath -Raw -Encoding UTF8 | ConvertFrom-Json
    if ($j.dest) { $cfg.dest = $j.dest }
    if ($null -ne $j.copyTo) { $cfg.copyTo = [string]$j.copyTo }
    if ($null -ne $j.wifi) { $cfg.wifi = [bool]$j.wifi }
    if ($null -ne $j.deleteDays) { $cfg.deleteDays = [int]$j.deleteDays }
    if ($null -ne $j.minFreeGB) { $cfg.minFreeGB = [int]$j.minFreeGB }
    if ($j.wireless) { $cfg.wireless = @($j.wireless | ForEach-Object { [string]$_ }) }
    if ($j.got) { $j.got.PSObject.Properties | ForEach-Object { $cfg.got[$_.Name] = [long]$_.Value } }
}
if ($Dest) { $cfg.dest = $Dest }
if ($PSBoundParameters.ContainsKey('CopyTo')) { $cfg.copyTo = $CopyTo }
if ($WiFi) { $cfg.wifi = $true }
if ($NoWiFi) { $cfg.wifi = $false }
if ($DeleteFromPhoneAfterDays -ge 0) { $cfg.deleteDays = $DeleteFromPhoneAfterDays }
if ($MinFreeGB -gt 0) { $cfg.minFreeGB = $MinFreeGB }

function Save-Config {
    $o = [ordered]@{ dest = $cfg.dest; copyTo = $cfg.copyTo; wifi = $cfg.wifi; deleteDays = $cfg.deleteDays; minFreeGB = $cfg.minFreeGB; wireless = @($cfg.wireless | Select-Object -Unique); got = $cfg.got }
    ($o | ConvertTo-Json -Depth 4) | Set-Content -Path $cfgPath -Encoding UTF8
}
Save-Config

New-Item -ItemType Directory -Force -Path $cfg.dest | Out-Null
$logPath = Join-Path $cfg.dest 'sync.log'
function Write-Log([string]$msg) {
    $line = '{0:yyyy-MM-dd HH:mm:ss}  {1}' -f (Get-Date), $msg
    Add-Content -Path $logPath -Value $line -Encoding UTF8
    Write-Host $line
}

function Find-Adb {
    $direct = @(
        (Join-Path $PSScriptRoot 'adb\adb.exe'),
        (Join-Path $env:LOCALAPPDATA 'AlshabhSharedAdb\adb.exe'),
        (Join-Path $env:LOCALAPPDATA 'Programs\BaqatManager\adb\adb.exe'),
        (Join-Path $env:LOCALAPPDATA 'Programs\Alshabh POS\adb\adb.exe'),
        (Join-Path $env:LOCALAPPDATA 'Programs\AlshabhPOS\adb\adb.exe'),
        (Join-Path $env:LOCALAPPDATA 'ShabhControl\tools\adb.exe'),
        'D:\ShabhControl\tools\adb.exe',
        (Join-Path $env:USERPROFILE '.gemini\antigravity\bin\adb.exe')
    )
    foreach ($d in $direct) { if (Test-Path $d) { return $d } }
    $c = Get-Command adb -ErrorAction SilentlyContinue
    if ($c) { return $c.Source }
    $roots = @("$env:LOCALAPPDATA\Microsoft\WinGet\Packages", "$env:LOCALAPPDATA\Android\Sdk\platform-tools", 'C:\platform-tools')
    foreach ($r in $roots) {
        if (Test-Path $r) {
            $f = Get-ChildItem -Path $r -Filter adb.exe -Recurse -ErrorAction SilentlyContinue | Select-Object -First 1
            if ($f) { return $f.FullName }
        }
    }
    try {
        $shared = Join-Path $env:LOCALAPPDATA 'AlshabhSharedAdb'
        New-Item -ItemType Directory -Force $shared | Out-Null
        $tmp = Join-Path ([IO.Path]::GetTempPath()) "fg_adb_$(Get-Random)"
        New-Item -ItemType Directory -Force $tmp | Out-Null
        $zip = Join-Path $tmp 'pt.zip'
        Invoke-WebRequest -Uri 'https://dl.google.com/android/repository/platform-tools-latest-windows.zip' -OutFile $zip -UseBasicParsing -TimeoutSec 60
        Expand-Archive -Path $zip -DestinationPath $tmp -Force
        foreach ($fn in @('adb.exe', 'AdbWinApi.dll', 'AdbWinUsbApi.dll')) {
            $sf = Join-Path $tmp "platform-tools\$fn"
            if (Test-Path $sf) { Copy-Item $sf (Join-Path $shared $fn) -Force }
        }
        Remove-Item $tmp -Recurse -Force -ErrorAction SilentlyContinue
        $dl = Join-Path $shared 'adb.exe'
        if (Test-Path $dl) { return $dl }
    } catch {}
    return $null
}
$adb = Find-Adb
if (-not $adb) { Write-Log 'adb.exe not found'; exit 1 }

# Mirror ADB to shared folder so BaqatManager / AlshabhPOS / ShabhControl all share it
try {
    $sharedDir = Join-Path $env:LOCALAPPDATA 'AlshabhSharedAdb'
    $sharedExe = Join-Path $sharedDir 'adb.exe'
    if (-not (Test-Path $sharedExe)) {
        New-Item -ItemType Directory -Force $sharedDir | Out-Null
        $srcDir = Split-Path -Parent $adb
        foreach ($fn in @('adb.exe', 'AdbWinApi.dll', 'AdbWinUsbApi.dll')) {
            $sf = Join-Path $srcDir $fn
            if (Test-Path $sf) { Copy-Item $sf (Join-Path $sharedDir $fn) -Force }
        }
    }
} catch {}

function Invoke-Adb([string]$serial, [string[]]$a) {
    # adb writes progress to stderr: in 5.1 that is a terminating error under 'Stop'.
    $ErrorActionPreference = 'Continue'
    $out = & $adb -s $serial @a 2>&1
    return ($out | Out-String)
}

function Get-FreeGB([string]$path) {
    $root = [System.IO.Path]::GetPathRoot((Resolve-Path $path).Path)
    $d = New-Object System.IO.DriveInfo($root)
    return [math]::Floor($d.AvailableFreeSpace / 1GB)
}

# Make room: drop the oldest synced day folders under Dest (only our own yyyy\mm\dd folders).
function Clear-OldDays {
    $guard = 0
    while ((Get-FreeGB $cfg.dest) -lt $cfg.minFreeGB -and $guard -lt 60) {
        $guard++
        $days = Get-ChildItem -Path $cfg.dest -Directory -ErrorAction SilentlyContinue | ForEach-Object {
            Get-ChildItem -Path $_.FullName -Directory -ErrorAction SilentlyContinue | Where-Object { $_.Name -match '^\d{4}$' } | ForEach-Object {
                Get-ChildItem -Path $_.FullName -Directory | ForEach-Object { Get-ChildItem -Path $_.FullName -Directory }
            }
        } | Where-Object { $_.FullName -match '\\\d{4}\\\d{2}\\\d{2}$' } | Sort-Object { $_.FullName.Substring($_.FullName.Length - 10) }
        $oldest = $days | Select-Object -First 1
        if (-not $oldest) { return $false }
        Remove-Item -Recurse -Force $oldest.FullName
        Write-Log "Disk nearly full: removed old day $($oldest.FullName)"
    }
    return $true
}

if ($cfg.wifi) {
    $ErrorActionPreference = 'Continue'
    try {
        $mdnsOut = (& $adb mdns services 2>$null | Out-String)
        foreach ($m in ([regex]::Matches($mdnsOut, '(\d+\.\d+\.\d+\.\d+:\d+)'))) {
            & $adb connect $m.Groups[1].Value 2>$null | Out-Null
        }
        $sharedJson = Join-Path $env:LOCALAPPDATA 'AlshabhSharedAdb\trusted_devices.json'
        if (Test-Path $sharedJson) {
            $sharedList = Get-Content $sharedJson -Raw -Encoding UTF8 | ConvertFrom-Json
            foreach ($sd in $sharedList) {
                if ($sd.ip) { & $adb connect "$($sd.ip):5555" 2>$null | Out-Null }
            }
        }
        foreach ($w in $cfg.wireless) {
            if ($w) { & $adb connect $w 2>$null | Out-Null }
        }
    } catch {}
    $ErrorActionPreference = 'Stop'
}

$devices = @()
$ErrorActionPreference = 'Continue'
$devList = (& $adb devices -l 2>$null | Out-String) -split "`r?`n"
$ErrorActionPreference = 'Stop'
foreach ($line in $devList) {
    if ($line -match '^(\S+)\s+device\s+(.*)$') {
        $serial = $Matches[1]; $rest = $Matches[2]
        $usb = $rest -match '\busb:'
        if ($usb) {
            # Auto-enable persistent wireless debugging & prevent Wi-Fi sleep on any plugged USB device
            Invoke-Adb $serial @('shell', 'settings', 'put', 'global', 'wifi_sleep_policy', '2') | Out-Null
            Invoke-Adb $serial @('shell', 'settings', 'put', 'global', 'adb_enabled', '1') | Out-Null
            $ErrorActionPreference = 'Continue'
            & $adb -s $serial tcpip 5555 2>$null | Out-Null
            $route = Invoke-Adb $serial @('shell', 'ip', 'route', 'show', 'dev', 'wlan0')
            if ($route -match 'src\s+(\d+\.\d+\.\d+\.\d+)') {
                $ep = "$($Matches[1]):5555"
                if ($cfg.wireless -notcontains $ep) {
                    $cfg.wireless += $ep
                    Save-Config
                    Write-Log "Auto-enabled wireless ADB on $ep ($serial)"
                }
            }
            $ErrorActionPreference = 'Stop'
        }
        if ($usb -or $cfg.wifi) { $devices += [pscustomobject]@{ serial = $serial; usb = $usb; info = $rest } }
    }
}
if ($devices.Count -eq 0) { exit 0 }

$copied = 0
$copiedMB = 0
foreach ($dev in $devices) {
    $s = $dev.serial
    if ((Invoke-Adb $s @('shell', 'pm', 'path', 'com.flipcover.flip_cover_hub')) -notmatch 'package:') { continue }
    $model = (Invoke-Adb $s @('shell', 'getprop', 'ro.product.model')).Trim()
    $hw = (Invoke-Adb $s @('shell', 'getprop', 'ro.serialno')).Trim()
    if (-not $hw) { $hw = $s }
    $camera = ($model -replace '[^A-Za-z0-9_-]', '')
    if (-not $camera) { $camera = 'Phone' }
    $camera = "$camera-" + $hw.Substring([math]::Max(0, $hw.Length - 4))

    # name,size,mtime for every recording and face shot; the newest file may still be recording.
    # No quotes inside: Windows PowerShell 5.1 drops them on the way to adb.
    $listCmd = 'for f in /sdcard/Movies/FlipSurveillance/*/*.mp4 /sdcard/Music/FlipSurveillance/*/*.m4a /sdcard/Pictures/FlipGuard/Faces/*/*.jpg; do [ -f $f ] && stat -c %n,%s,%Y $f; done'
    $raw = Invoke-Adb $s @('shell', $listCmd)
    $now = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
    $files = @()
    foreach ($l in ($raw -split "`r?`n")) {
        $p = $l.Trim().Split(',')
        if ($p.Count -ne 3) { continue }
        $files += [pscustomobject]@{ path = $p[0]; size = [long]$p[1]; mtime = [long]$p[2] }
    }
    # Newest first: if the PC disk runs short, the recent days are the ones kept.
    $files = $files | Sort-Object mtime -Descending
    $how = 'Wi-Fi'
    if ($dev.usb) { $how = 'cable' }
    $toGet = @($files | Where-Object { ($now - $_.mtime) -gt 120 -and $cfg.got["$hw|$($_.path)"] -ne $_.size })
    if ($toGet.Count -gt 0) { Write-Log "$camera ($how): $($toGet.Count) new file(s)" }

    if ($Max -gt 0) { $toGet = @($toGet | Sort-Object size | Select-Object -First $Max) }
    foreach ($f in $toGet) {
        if (-not (Clear-OldDays)) { Write-Log 'PC disk full and nothing old left to remove: stopping'; break }
        $name = [System.IO.Path]::GetFileName($f.path)
        $day = $null
        if ($name -match '(20\d{2})(\d{2})(\d{2})') { $day = @($Matches[1], $Matches[2], $Matches[3]) }
        elseif ($f.path -match '/(20\d{2})-(\d{2})-(\d{2})/') { $day = @($Matches[1], $Matches[2], $Matches[3]) }
        else { $t = [DateTimeOffset]::FromUnixTimeSeconds($f.mtime).LocalDateTime; $day = @($t.ToString('yyyy'), $t.ToString('MM'), $t.ToString('dd')) }
        $sub = 'Videos'
        if ($f.path -like '*/Faces/*') { $sub = 'Faces' } elseif ($f.path -like '*.m4a') { $sub = 'Audio' }
        $folder = Join-Path $cfg.dest (Join-Path $camera (Join-Path $day[0] (Join-Path $day[1] $day[2])))
        if ($sub -ne 'Videos') { $folder = Join-Path $folder $sub }
        New-Item -ItemType Directory -Force -Path $folder | Out-Null
        $target = Join-Path $folder $name
        $part = "$target.part"
        Invoke-Adb $s @('pull', $f.path, $part) | Out-Null
        if (-not (Test-Path $part) -or (Get-Item $part).Length -ne $f.size) {
            Remove-Item -Force $part -ErrorAction SilentlyContinue
            Write-Log "Failed (will retry): $name"
            continue
        }
        Move-Item -Force $part $target
        (Get-Item $target).LastWriteTime = [DateTimeOffset]::FromUnixTimeSeconds($f.mtime).LocalDateTime
        if ($cfg.copyTo) {
            try {
                $second = $folder.Replace($cfg.dest, $cfg.copyTo)
                New-Item -ItemType Directory -Force -Path $second | Out-Null
                Copy-Item -Force $target (Join-Path $second $name)
            } catch {
                Write-Log "Second copy failed for $name : $($_.Exception.Message)"
            }
        }
        $cfg.got["$hw|$($f.path)"] = $f.size
        Save-Config
        $copied++
        $copiedMB += [math]::Round($f.size / 1MB)
        # Phone clean-up only for files verified on the PC and older than the chosen days.
        if ($cfg.deleteDays -gt 0 -and ($now - $f.mtime) -gt ($cfg.deleteDays * 86400)) {
            Invoke-Adb $s @('shell', 'rm', $f.path) | Out-Null
            Invoke-Adb $s @('shell', 'am', 'broadcast', '-a', 'android.intent.action.MEDIA_SCANNER_SCAN_FILE', '-d', "file://$($f.path)") | Out-Null
        }
    }
}

if ($copied -gt 0) {
    Write-Log "Done: $copied file(s), $copiedMB MB"
    try {
        Add-Type -AssemblyName System.Windows.Forms
        $n = New-Object System.Windows.Forms.NotifyIcon
        $n.Icon = [System.Drawing.SystemIcons]::Information
        $n.Visible = $true
        $n.ShowBalloonTip(8000, 'FlipGuard', ("اتسحب {0} فيديو ({1} ميجا) من الموبايل" -f $copied, $copiedMB), 'Info')
        Start-Sleep 9
        $n.Dispose()
    } catch {}
}
$lock.Close()
