# Copies/downloads the official Flowseal/tg-ws-proxy release (MIT) into
# desktop/runtime/windows-x64/TgWsProxy.exe.
# Usage: powershell -ExecutionPolicy Bypass -File desktop\scripts\build-tgws.ps1
param(
    [string]$Python = "python",
    [string]$Version = "v1.12.0"
)
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$runtime = Join-Path $root "runtime\windows-x64"
New-Item -ItemType Directory -Force -Path $runtime | Out-Null
$dest = Join-Path $runtime "TgWsProxy.exe"
$url = "https://github.com/Flowseal/tg-ws-proxy/releases/download/$Version/TgWsProxy_windows.exe"
if (-not (Test-Path $dest)) {
    Write-Host "Downloading $url"
    Invoke-WebRequest -Uri $url -OutFile $dest -UseBasicParsing
}
if (-not (Test-Path $dest)) { throw "TgWsProxy.exe missing after download" }
Write-Host ("Ready: {0} (Flowseal/tg-ws-proxy {1})" -f $dest, $Version)
