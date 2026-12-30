# Packages the Windows x64 release zip with the same layout as the 2.3.0 release.
param(
    [Parameter(Mandatory = $true)][string]$Version,
    [string]$Binary = ""
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$repo = Split-Path -Parent $root
$dist = Join-Path $root "dist"
$name = "ZapretDesyncDPI-$Version-windows-x64"
$stage = Join-Path $dist $name
$zip = Join-Path $dist "$name.zip"
$notes = Join-Path $repo "docs\releases\release-notes-$Version.md"
if (-not (Test-Path -LiteralPath $notes -PathType Leaf)) {
    $notes = Join-Path $repo "release-notes-$Version.md"
}

if (-not $Binary) {
    # Both host-target and explicit --target builds can exist in target/.
    # Never pick a stale one: select the newest release binary by timestamp.
    $candidates = @(
        (Join-Path $root "target\x86_64-pc-windows-msvc\release\ZapretDesyncDPI.exe"),
        (Join-Path $root "target\release\ZapretDesyncDPI.exe")
    ) | Where-Object { Test-Path -LiteralPath $_ -PathType Leaf } |
        ForEach-Object { Get-Item -LiteralPath $_ } |
        Sort-Object LastWriteTime -Descending
    $Binary = ($candidates | Select-Object -First 1).FullName
}
if (-not $Binary -or -not (Test-Path -LiteralPath $Binary -PathType Leaf)) {
    throw "ZapretDesyncDPI.exe not found; build the desktop release first"
}
$binaryInfo = Get-Item -LiteralPath $Binary
Write-Host ("Using binary: {0} ({1} bytes, built {2:yyyy-MM-dd HH:mm:ss})" -f `
    $binaryInfo.FullName, $binaryInfo.Length, $binaryInfo.LastWriteTime)

$required = @(
    $Binary,
    (Join-Path $root "runtime\windows-x64\hev-socks5-tunnel.exe"),
    (Join-Path $root "runtime\windows-x64\wintun.dll"),
    (Join-Path $root "runtime\windows-x64\TgWsProxy.exe"),
    (Join-Path $root "README.md"),
    $notes,
    (Join-Path $repo "THIRD_PARTY_NOTICES.md"),
    (Join-Path $repo "LICENSE"),
    (Join-Path $root "assets\Flowseal-LICENSE.txt")
)
foreach ($p in $required) {
    if (-not (Test-Path -LiteralPath $p -PathType Leaf)) {
        throw "Required packaging input is missing: $p"
    }
}

if (Test-Path -LiteralPath $stage) { Remove-Item -Recurse -Force $stage }
New-Item -ItemType Directory -Force -Path (Join-Path $stage "licenses") | Out-Null
Copy-Item -LiteralPath $Binary -Destination (Join-Path $stage "ZapretDesyncDPI.exe")
Copy-Item -LiteralPath (Join-Path $root "runtime\windows-x64\hev-socks5-tunnel.exe") -Destination $stage
Copy-Item -LiteralPath (Join-Path $root "runtime\windows-x64\wintun.dll") -Destination $stage
Copy-Item -LiteralPath (Join-Path $root "runtime\windows-x64\TgWsProxy.exe") -Destination $stage
Copy-Item -LiteralPath (Join-Path $root "README.md") -Destination $stage
Copy-Item -LiteralPath $notes -Destination (Join-Path $stage "release-notes-$Version.md")
Copy-Item -LiteralPath (Join-Path $repo "THIRD_PARTY_NOTICES.md") -Destination $stage
Copy-Item -LiteralPath (Join-Path $repo "LICENSE") -Destination $stage
Copy-Item -LiteralPath (Join-Path $root "assets\Flowseal-LICENSE.txt") -Destination (Join-Path $stage "licenses\Flowseal-LICENSE.txt")

if (Test-Path -LiteralPath $zip) { Remove-Item -Force $zip }
Compress-Archive -Path $stage -DestinationPath $zip -Force
Remove-Item -Recurse -Force $stage
Write-Host "Packaged: $zip ($((Get-Item -LiteralPath $zip).Length) bytes)"
