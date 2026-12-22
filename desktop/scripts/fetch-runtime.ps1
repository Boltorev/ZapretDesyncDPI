# Downloads desktop runtimes for Windows x64:
#   - hev-socks5-tunnel.exe + wintun.dll (TUN dataplane)
#   - TgWsProxy.exe (official Flowseal/tg-ws-proxy, MIT)
param(
    [string]$Version = "2.20.0",
    [string]$TgWsVersion = "v1.12.0"
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$runtime = Join-Path $root "runtime\windows-x64"
New-Item -ItemType Directory -Force -Path $runtime | Out-Null

# --- hev-socks5-tunnel ---
$zipName = "hev-socks5-tunnel-win-x64-$Version.zip"
$zipPath = Join-Path $root "runtime\$zipName"
$hevUrl = "https://github.com/heiher/hev-socks5-tunnel/releases/download/$Version/hev-socks5-tunnel-win-x64.zip"

if (-not (Test-Path $zipPath)) {
    Write-Host "Downloading $hevUrl"
    Invoke-WebRequest -Uri $hevUrl -OutFile $zipPath -UseBasicParsing
}

$extract = Join-Path $root "runtime\_extract_win"
if (Test-Path $extract) { Remove-Item -Recurse -Force $extract }
Expand-Archive -Path $zipPath -DestinationPath $extract -Force
Get-ChildItem -Path $extract -Recurse -File |
    Where-Object { $_.Name -in @("hev-socks5-tunnel.exe", "wintun.dll") } |
    ForEach-Object { Copy-Item $_.FullName (Join-Path $runtime $_.Name) -Force }
Remove-Item -Recurse -Force $extract

foreach ($file in @("hev-socks5-tunnel.exe", "wintun.dll")) {
    $path = Join-Path $runtime $file
    if (-not (Test-Path $path)) {
        throw "Runtime file missing after extraction: $file"
    }
    Write-Host ("Ready: {0} ({1} bytes)" -f $path, (Get-Item $path).Length)
}

# --- Flowseal/tg-ws-proxy (official MIT release) ---
$tgwsUrl = "https://github.com/Flowseal/tg-ws-proxy/releases/download/$TgWsVersion/TgWsProxy_windows.exe"
$tgwsPath = Join-Path $runtime "TgWsProxy.exe"
if (-not (Test-Path $tgwsPath)) {
    Write-Host "Downloading $tgwsUrl"
    Invoke-WebRequest -Uri $tgwsUrl -OutFile $tgwsPath -UseBasicParsing
}
if (-not (Test-Path $tgwsPath)) {
    throw "TgWsProxy.exe missing after download"
}
Write-Host ("Ready: {0} ({1} bytes)" -f $tgwsPath, (Get-Item $tgwsPath).Length)
