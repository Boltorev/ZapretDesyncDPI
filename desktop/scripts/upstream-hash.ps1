# Shared SHA-256 verification helpers for desktop runtime downloads.
# Dot-source from PowerShell scripts: . "$PSScriptRoot/upstream-hash.ps1"

$script:UpstreamHashManifest = Join-Path $PSScriptRoot "upstream-hashes.txt"

function Get-UpstreamHash {
    param([Parameter(Mandatory = $true)][string]$Asset)
    foreach ($line in Get-Content -LiteralPath $script:UpstreamHashManifest) {
        if ($line -match '^([0-9a-fA-F]{64})\s{2}(.+?)\s*$' -and $Matches[2] -eq $Asset) {
            return $Matches[1].ToLowerInvariant()
        }
    }
    throw "No pinned SHA-256 for '$Asset' in $script:UpstreamHashManifest"
}

function Assert-UpstreamHash {
    param(
        [Parameter(Mandatory = $true)][string]$Path,
        [Parameter(Mandatory = $true)][string]$Asset
    )
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) {
        throw "File to verify is missing: $Path"
    }
    $expected = Get-UpstreamHash $Asset
    $actual = (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($actual -ne $expected) {
        throw ("SHA-256 mismatch for {0} ({1}): expected {2}, got {3}" -f $Asset, $Path, $expected, $actual)
    }
    Write-Host ("SHA-256 OK: {0}" -f $Asset)
}
