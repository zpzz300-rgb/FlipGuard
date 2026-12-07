<#
  Runs FlipGuard-Archive.ps1 every hour (and when you log in), hidden, so each day's pack
  lands on this PC by itself.

      .\Install-FlipGuardArchive.ps1 -Url "http://PHONE-IP:8080/?k=KEY" [-Dest D:\FlipGuard]
      .\Install-FlipGuardArchive.ps1 -Remove
#>
param(
    [string]$Url,
    [string]$Dest = 'D:\FlipGuard',
    [switch]$Remove
)

$ErrorActionPreference = 'Stop'
$taskName = 'FlipGuard Archive'

if ($Remove) {
    Unregister-ScheduledTask -TaskName $taskName -Confirm:$false -ErrorAction SilentlyContinue
    Write-Host 'Removed.'
    exit 0
}

$script = Join-Path $PSScriptRoot 'FlipGuard-Archive.ps1'
if (-not (Test-Path $script)) { throw "Missing $script" }

# Save the link and folder once (also checks that the phone answers).
$first = @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', $script, '-Dest', $Dest)
if ($Url) { $first += @('-Url', $Url) }
& powershell.exe @first

$arg = "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File `"$script`""
$action = New-ScheduledTaskAction -Execute 'powershell.exe' -Argument $arg
$hourly = New-ScheduledTaskTrigger -Once -At ((Get-Date).Date.AddHours((Get-Date).Hour + 1)) `
    -RepetitionInterval (New-TimeSpan -Hours 1) -RepetitionDuration (New-TimeSpan -Days 3650)
$logon = New-ScheduledTaskTrigger -AtLogOn -User $env:USERNAME
$settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries `
    -ExecutionTimeLimit (New-TimeSpan -Hours 4) -MultipleInstances IgnoreNew

Register-ScheduledTask -TaskName $taskName -Action $action -Trigger @($hourly, $logon) -Settings $settings `
    -Description 'Copies the FlipGuard day packs from the phone over Wi-Fi' -Force | Out-Null

Write-Host "Installed: '$taskName' runs every hour. Archive: $Dest"
