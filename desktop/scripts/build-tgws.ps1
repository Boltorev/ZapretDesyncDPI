# Builds our own headless ZapretTgWsProxy.exe from desktop/tgws with PyInstaller.
# Usage: powershell -ExecutionPolicy Bypass -File desktop\scripts\build-tgws.ps1
param(
    [string]$Python = "python"
)
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$tgws = Join-Path $root "tgws"
$runtime = Join-Path $root "runtime\windows-x64"
$venv = Join-Path $tgws ".build-venv-win"
$vpy = Join-Path $venv "Scripts\python.exe"
New-Item -ItemType Directory -Force -Path $runtime | Out-Null
if (-not (Test-Path $vpy)) {
    & $Python -m venv $venv
}
& $vpy -m pip install --disable-pip-version-check -q --upgrade pip
& $vpy -m pip install --disable-pip-version-check -q -r (Join-Path $tgws "requirements.txt")
$dist = Join-Path $tgws "dist-win"
$work = Join-Path $tgws ".pyinstaller-win"
$spec = Join-Path $tgws ".spec-win"
foreach ($d in @($dist, $work, $spec)) {
    if (Test-Path $d) { Remove-Item -Recurse -Force $d }
    New-Item -ItemType Directory -Force -Path $d | Out-Null
}
Push-Location $tgws
try {
    & $vpy -m PyInstaller --noconfirm --clean --onefile --name ZapretTgWsProxy `
        --distpath $dist --workpath $work --specpath $spec --paths $tgws `
        --collect-all certifi --collect-submodules proxy --collect-submodules httpx `
        --collect-submodules h2 --hidden-import proxy.tg_ws_proxy tgws_main.py
} finally { Pop-Location }
Copy-Item (Join-Path $dist "ZapretTgWsProxy.exe") (Join-Path $runtime "ZapretTgWsProxy.exe") -Force
Write-Host ("Ready: " + (Join-Path $runtime "ZapretTgWsProxy.exe"))
