# Copies/downloads the official Flowseal/tg-ws-proxy release (MIT) into
# desktop/runtime/windows-x64/TgWsProxy.exe and verifies its SHA-256.
# Usage: powershell -ExecutionPolicy Bypass -File desktop\scripts\build-tgws.ps1
param(
    [string]$Python = "python",
    [string]$Version = "v1.12.0"
)
$ErrorActionPreference = "Stop"
. "$PSScriptRoot/upstream-hash.ps1"
$root = Split-Path -Parent $PSScriptRoot
$runtime = Join-Path $root "runtime\windows-x64"
New-Item -ItemType Directory -Force -Path $runtime | Out-Null
$dest = Join-Path $runtime "TgWsProxy.exe"
$url = "https://github.com/Flowseal/tg-ws-proxy/releases/download/$Version/TgWsProxy_windows.exe"
if (-not (Test-Path $dest)) {
    $tmp = Join-Path $runtime "TgWsProxy.exe.download"
    if (Test-Path $tmp) { Remove-Item -Force $tmp }
    Write-Host "Downloading $url"
    Invoke-WebRequest -Uri $url -OutFile $tmp -UseBasicParsing
    Assert-UpstreamHash $tmp "TgWsProxy_windows.exe"
    Move-Item -Force $tmp $dest
} else {
    Assert-UpstreamHash $dest "TgWsProxy_windows.exe"
}
if (-not (Test-Path $dest)) { throw "TgWsProxy.exe missing after download" }
Write-Host ("Ready: {0} (Flowseal/tg-ws-proxy {1})" -f $dest, $Version)
