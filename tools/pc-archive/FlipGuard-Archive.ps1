<#
  FlipGuard archive: copies each day's pack (summary video + report + face shots) from the
  phone to this PC over Wi-Fi, one ZIP per day, filed by date:

      D:\FlipGuard\2026\12\FlipGuard_2026-12-07.zip   (and extracted next to it)

  First time:   .\FlipGuard-Archive.ps1 -Url "http://192.168.1.103:8080/?k=xxxxxxxx"
                (the link is in the app: Settings > ملخص اليوم وأرشيف الكمبيوتر)
  After that:   .\FlipGuard-Archive.ps1        (Install-FlipGuardArchive.ps1 runs it every hour)

  -Raw         also copy the full recordings of each day (big: several GB a day)
  -NoExtract   keep only the ZIP files
  -Dest        archive folder (default D:\FlipGuard)

  Works with Windows PowerShell 5.1 and PowerShell 7.
#>
param(
    [string]$Url,
    [string]$Dest,
    [switch]$Raw,
    [switch]$NoExtract,
    [int]$Days = 31
)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'   # the progress bar makes downloads 10x slower in 5.1
Add-Type -AssemblyName System.IO.Compression.FileSystem

$cfgDir = Join-Path $env:APPDATA 'FlipGuard'
$cfgPath = Join-Path $cfgDir 'archive.json'
New-Item -ItemType Directory -Force -Path $cfgDir | Out-Null

$cfg = @{ url = ''; dest = 'D:\FlipGuard'; got = @{} }
if (Test-Path $cfgPath) {
    $j = Get-Content $cfgPath -Raw -Encoding UTF8 | ConvertFrom-Json
    if ($j.url) { $cfg.url = $j.url }
    if ($j.dest) { $cfg.dest = $j.dest }
    if ($j.got) { $j.got.PSObject.Properties | ForEach-Object { $cfg.got[$_.Name] = [long]$_.Value } }
}
if ($Url) { $cfg.url = $Url }
if ($Dest) { $cfg.dest = $Dest }

function Save-Config {
    $o = [ordered]@{ url = $cfg.url; dest = $cfg.dest; got = $cfg.got }
    ($o | ConvertTo-Json -Depth 4) | Set-Content -Path $cfgPath -Encoding UTF8
}

New-Item -ItemType Directory -Force -Path $cfg.dest | Out-Null
$logPath = Join-Path $cfg.dest 'archive.log'
function Write-Log([string]$msg) {
    $line = '{0:yyyy-MM-dd HH:mm:ss}  {1}' -f (Get-Date), $msg
    Add-Content -Path $logPath -Value $line -Encoding UTF8
    Write-Host $line
}

if (-not $cfg.url) {
    Write-Host 'Give the link from the app once:  .\FlipGuard-Archive.ps1 -Url "http://PHONE-IP:8080/?k=KEY"'
    exit 1
}

$u = [Uri]$cfg.url
$key = ''
if ($u.Query -match '[?&]k=([^&]+)') { $key = $Matches[1] }
if (-not $key) { Write-Host 'The link has no key (?k=...). Copy it again from the app.'; exit 1 }
$port = $u.Port
$phoneHost = $u.Host

function Test-Phone([string]$h) {
    try {
        $r = Invoke-RestMethod -Uri ("http://{0}:{1}/api/ping?k={2}" -f $h, $port, $key) -TimeoutSec 4
        return ($r.app -eq 'flipguard')
    } catch { return $false }
}

# The phone's address changes when the router restarts: look for it on the local network.
function Find-Phone {
    $nets = Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue |
        Where-Object { $_.IPAddress -notlike '127.*' -and $_.IPAddress -notlike '169.254.*' -and $_.PrefixLength -ge 16 }
    foreach ($n in $nets) {
        $base = ($n.IPAddress -split '\.')[0..2] -join '.'
        $tasks = @{}
        foreach ($i in 1..254) {
            $ip = "$base.$i"
            $c = New-Object System.Net.Sockets.TcpClient
            $tasks[$ip] = @($c, $c.ConnectAsync($ip, $port))
        }
        Start-Sleep -Milliseconds 900
        $open = @()
        foreach ($ip in $tasks.Keys) {
            $c = $tasks[$ip][0]; $t = $tasks[$ip][1]
            if ($t.IsCompleted -and -not $t.IsFaulted -and $c.Connected) { $open += $ip }
            try { $c.Close() } catch {}
        }
        foreach ($ip in $open) { if (Test-Phone $ip) { return $ip } }
    }
    return $null
}

if (-not (Test-Phone $phoneHost)) {
    $found = Find-Phone
    if (-not $found) {
        Write-Log 'Phone not found on the network (is it on Wi-Fi with the archive switch on?)'
        exit 2
    }
    if ($found -ne $phoneHost) {
        Write-Log "Phone moved: $phoneHost -> $found"
        $phoneHost = $found
        $cfg.url = "http://{0}:{1}/?k={2}" -f $phoneHost, $port, $key
        Save-Config
    }
}
$base = "http://{0}:{1}" -f $phoneHost, $port

$list = Invoke-RestMethod -Uri "$base/api/days?k=$key" -TimeoutSec 20
$today = Get-Date -Format 'yyyyMMdd'
$got = 0

foreach ($d in $list.days) {
    if (-not $d.packed) { continue }
    $day = [string]$d.day
    $madeAt = [long]$d.madeAt
    $yyyy = $day.Substring(0, 4); $mm = $day.Substring(4, 2); $dd = $day.Substring(6, 2)
    $folder = Join-Path $cfg.dest (Join-Path $yyyy $mm)
    New-Item -ItemType Directory -Force -Path $folder | Out-Null
    $name = "FlipGuard_$yyyy-$mm-$dd"
    $zip = Join-Path $folder "$name.zip"

    # A pack made again (today's "so far", or the final one at night) replaces the old one.
    $have = 0
    if ($cfg.got.ContainsKey($day)) { $have = $cfg.got[$day] }
    if ((Test-Path $zip) -and $have -ge $madeAt) { continue }

    $part = "$zip.part"
    try {
        Invoke-WebRequest -Uri "$base/api/pack/$day.zip?k=$key" -OutFile $part -TimeoutSec 3600 -UseBasicParsing
        # The ZIP must open (a dropped Wi-Fi leaves a cut file without its directory).
        $z = [System.IO.Compression.ZipFile]::OpenRead($part); $n = $z.Entries.Count; $z.Dispose()
        Move-Item -Force $part $zip
        if (-not $NoExtract) {
            $out = Join-Path $folder $name
            if (Test-Path $out) { Remove-Item -Recurse -Force $out }
            [System.IO.Compression.ZipFile]::ExtractToDirectory($zip, $folder)
        }
        $cfg.got[$day] = $madeAt
        Save-Config
        $mb = [math]::Round((Get-Item $zip).Length / 1MB, 1)
        Write-Log "Got $name.zip ($mb MB, $n files)"
        $got++
    } catch {
        Remove-Item -Force $part -ErrorAction SilentlyContinue
        Write-Log "Failed $name : $($_.Exception.Message)"
    }

    if ($Raw -and $day -ne $today) {
        $rawDir = Join-Path (Join-Path $folder $name) 'raw'
        New-Item -ItemType Directory -Force -Path $rawDir | Out-Null
        $files = (Invoke-RestMethod -Uri "$base/api/raw/$day?k=$key" -TimeoutSec 20).files
        foreach ($f in $files) {
            $target = Join-Path $rawDir $f.name
            if ((Test-Path $target) -and ((Get-Item $target).Length -eq [long]$f.size)) { continue }
            try {
                Invoke-WebRequest -Uri "$base/download/$($f.id)?type=video&k=$key" -OutFile "$target.part" -TimeoutSec 7200 -UseBasicParsing
                Move-Item -Force "$target.part" $target
                Write-Log "Raw $($f.name)"
            } catch {
                Remove-Item -Force "$target.part" -ErrorAction SilentlyContinue
                Write-Log "Raw failed $($f.name): $($_.Exception.Message)"
            }
        }
    }
}

if ($got -eq 0) { Write-Log 'Up to date' }
