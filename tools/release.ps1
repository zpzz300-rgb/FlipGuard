# FlipGuard release script
# Usage (from the repo root):   powershell -File tools\release.ps1 -Notes "What changed"
#
# 1. Reads the version from pubspec.yaml (bump it there first, e.g. 1.6.0+6 -> 1.7.0+7).
# 2. Builds the signed release APK (ARM phones only).
# 3. Creates GitHub release v<version> with FlipGuard.apk attached.
#    Phones running FlipGuard pick it up automatically (background check every ~6h),
#    and the merchant link/QR always serves the newest release.
#
# IMPORTANT: always build on this PC. The APK is signed with
# %USERPROFILE%\.android\debug.keystore — a different key means existing installs
# can no longer update. Keep a backup copy of that file somewhere safe.

param(
    [string]$Notes = "",
    [switch]$Draft
)

$ErrorActionPreference = "Stop"
Set-Location (Split-Path $PSScriptRoot -Parent)

$line = Select-String -Path pubspec.yaml -Pattern '^version:\s*([0-9]+\.[0-9]+\.[0-9]+)' | Select-Object -First 1
if (-not $line) { throw "version not found in pubspec.yaml" }
$version = $line.Matches[0].Groups[1].Value
$tag = "v$version"
Write-Host "Releasing FlipGuard $tag" -ForegroundColor Cyan

gh release view $tag -R zpzz300-rgb/FlipGuard *> $null
if ($LASTEXITCODE -eq 0) { throw "Release $tag already exists. Bump the version in pubspec.yaml first." }

flutter build apk --release --target-platform android-arm,android-arm64
if ($LASTEXITCODE -ne 0) { throw "build failed" }

$out = Join-Path $env:TEMP "FlipGuard-release"
New-Item -ItemType Directory -Force $out | Out-Null
$apk = Join-Path $out "FlipGuard.apk"
Copy-Item build\app\outputs\flutter-apk\app-release.apk $apk -Force

if ([string]::IsNullOrWhiteSpace($Notes)) { $Notes = "FlipGuard $tag" }
$notesFile = Join-Path $out "notes.md"
@"
$Notes

**Download:** https://github.com/zpzz300-rgb/FlipGuard/releases/latest/download/FlipGuard.apk
"@ | Set-Content -Encoding utf8 $notesFile

$ghArgs = @($tag, $apk, "-R", "zpzz300-rgb/FlipGuard", "--title", "FlipGuard $tag", "--notes-file", $notesFile)
if ($Draft) { $ghArgs += "--draft" }
gh release create @ghArgs
if ($LASTEXITCODE -ne 0) { throw "gh release create failed" }

Write-Host "Done: https://github.com/zpzz300-rgb/FlipGuard/releases/tag/$tag" -ForegroundColor Green
