<#
  Runs FlipGuard-Sync.ps1 every 2 minutes (and at log-in), with no window, so the recordings
  are copied to this PC as soon as the phone is plugged in by cable.

      .\Install-FlipGuardSync.ps1 [-Dest D:\FlipGuard\Videos] [-CopyTo "<Cloud Home folder>"] [-WiFi]
      .\Install-FlipGuardSync.ps1 -Remove
#>
param(
    [string]$Dest = 'D:\FlipGuard\Videos',
    [string]$CopyTo,
    [switch]$WiFi,
    [switch]$Remove
)

$ErrorActionPreference = 'Stop'
$taskName = 'FlipGuard Sync'

if ($Remove) {
    Unregister-ScheduledTask -TaskName $taskName -Confirm:$false -ErrorAction SilentlyContinue
    Write-Host 'Removed.'
    exit 0
}

$script = Join-Path $PSScriptRoot 'FlipGuard-Sync.ps1'
if (-not (Test-Path $script)) { throw "Missing $script" }

# Save the choices once (the first sync itself runs from the task).
$first = @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', $script, '-Dest', $Dest, '-Max', '0')
if ($PSBoundParameters.ContainsKey('CopyTo')) { $first += @('-CopyTo', $CopyTo) }
if ($WiFi) { $first += '-WiFi' }
$cfgDir = Join-Path $env:APPDATA 'FlipGuard'
New-Item -ItemType Directory -Force -Path $cfgDir | Out-Null
# Only remember the settings now: a "no phone" run exits right away.
& powershell.exe @first | Out-Null

# conhost --headless: no console window flashing every 2 minutes.
$arg = "--headless powershell.exe -NoProfile -ExecutionPolicy Bypass -File `"$script`""
$action = New-ScheduledTaskAction -Execute 'conhost.exe' -Argument $arg
$every = New-ScheduledTaskTrigger -Once -At (Get-Date).AddMinutes(1) `
    -RepetitionInterval (New-TimeSpan -Minutes 2) -RepetitionDuration (New-TimeSpan -Days 3650)
$logon = New-ScheduledTaskTrigger -AtLogOn -User $env:USERNAME
$settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries `
    -ExecutionTimeLimit (New-TimeSpan -Hours 6) -MultipleInstances IgnoreNew

Register-ScheduledTask -TaskName $taskName -Action $action -Trigger @($every, $logon) -Settings $settings `
    -Description 'Copies FlipGuard recordings from the phone when it is plugged into this PC' -Force | Out-Null

Write-Host "Installed: '$taskName' checks every 2 minutes. Videos go to $Dest"
