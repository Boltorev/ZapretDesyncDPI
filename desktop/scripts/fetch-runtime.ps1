# Downloads desktop runtimes for Windows x64:
#   - hev-socks5-tunnel.exe + wintun.dll (TUN dataplane)
#   - TgWsProxy.exe (official Flowseal/tg-ws-proxy, MIT)
# All downloads and extracted binaries are checked against upstream-hashes.txt.
param(
    [string]$Version = "2.20.0",
    [string]$TgWsVersion = "v1.12.0"
)

$ErrorActionPreference = "Stop"
. "$PSScriptRoot/upstream-hash.ps1"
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
Assert-UpstreamHash $zipPath "hev-socks5-tunnel-win-x64.zip"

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
    Assert-UpstreamHash $path $file
    Write-Host ("Ready: {0} ({1} bytes)" -f $path, (Get-Item $path).Length)
}

# --- Flowseal/tg-ws-proxy (official MIT release) ---
$tgwsUrl = "https://github.com/Flowseal/tg-ws-proxy/releases/download/$TgWsVersion/TgWsProxy_windows.exe"
$tgwsPath = Join-Path $runtime "TgWsProxy.exe"
if (-not (Test-Path $tgwsPath)) {
    $tmpPath = Join-Path $runtime "TgWsProxy.exe.download"
    if (Test-Path $tmpPath) { Remove-Item -Force $tmpPath }
    Write-Host "Downloading $tgwsUrl"
    Invoke-WebRequest -Uri $tgwsUrl -OutFile $tmpPath -UseBasicParsing
    Assert-UpstreamHash $tmpPath "TgWsProxy_windows.exe"
    Move-Item -Force $tmpPath $tgwsPath
} else {
    # build-tgws.ps1 installs either the pinned patched binary (Windows release)
    # or the official upstream binary; accept both pinned hashes here.
    $actual = (Get-FileHash -LiteralPath $tgwsPath -Algorithm SHA256).Hash.ToLowerInvariant()
    $official = Get-UpstreamHash "TgWsProxy_windows.exe"
    $patched = Get-UpstreamHash "TgWsProxy_windows_patched.exe"
    if ($actual -ne $official -and $actual -ne $patched) {
        throw ("SHA-256 mismatch for TgWsProxy.exe ({0}): got {1}" -f $tgwsPath, $actual)
    }
    Write-Host "SHA-256 OK: TgWsProxy.exe"
}
if (-not (Test-Path $tgwsPath)) {
    throw "TgWsProxy.exe missing after download"
}
Write-Host ("Ready: {0} ({1} bytes)" -f $tgwsPath, (Get-Item $tgwsPath).Length)
