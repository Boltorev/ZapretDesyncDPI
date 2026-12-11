# ADB harness: build/install/start/probe/log/verdict, no human in the loop.
#
# The phone-side SOCKS5 listener is reached through `adb forward`, so the PC
# probe exercises the real VPN -> hev -> native path without touching the UI.
# If no device is attached, -DryRun still validates the harness and writes a
# machine-readable "blocked_no_device" verdict.
[CmdletBinding()]
param(
    [string]$Serial = "",
    [string]$Apk = "",
    [int]$Runs = 3,
    [string]$Hosts = "api.x.com,youtubei.googleapis.com,discord.com,pbs.twimg.com",
    [string]$OutDir = "baseline/adb",
    [int]$TimeoutSec = 180,
    [int]$DeviceSocksPort = 0,
    [string]$Package = "com.boltorev.zapretdesyncdpi",
    [switch]$NoAutoPort,
    [switch]$DryRun,
    [switch]$SkipInstall,
    [switch]$TestRestart
)

$ErrorActionPreference = 'Stop'
$EngineRoot = Split-Path -Parent $PSScriptRoot
$Utf8 = New-Object System.Text.UTF8Encoding($false)

function Resolve-Adb {
    $candidates = @()
    if ($env:ADB) { $candidates += $env:ADB }
    if ($env:ANDROID_HOME) { $candidates += (Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe') }
    if ($env:ANDROID_SDK_ROOT) { $candidates += (Join-Path $env:ANDROID_SDK_ROOT 'platform-tools\adb.exe') }
    $candidates += (Join-Path $EngineRoot '..\..\_android_sdk\platform-tools\adb.exe')
    $candidates += 'C:\Android\platform-tools\adb.exe'
    foreach ($c in $candidates) {
        if ($c -and (Test-Path $c)) { return (Resolve-Path $c).Path }
    }
    $cmd = Get-Command adb.exe -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    throw "adb.exe not found. Set `$env:ADB or ANDROID_HOME."
}

function Invoke-Adb {
    param([string[]]$Arguments)
    $all = @()
    if ($Serial) { $all += @('-s', $Serial) }
    $all += $Arguments
    $output = & $Adb @all 2>&1
    return @{ Code = $LASTEXITCODE; Output = ($output | Out-String).Trim() }
}

function Get-DeviceLines {
    $r = Invoke-Adb -Arguments @('devices', '-l')
    return ($r.Output -split "`r?`n" | Where-Object { $_ -match "\s+device\b" })
}

function Test-TcpPort {
    param([string]$HostName = '127.0.0.1', [int]$Port, [int]$TimeoutMs = 800)
    $client = New-Object System.Net.Sockets.TcpClient
    try {
        $iar = $client.BeginConnect($HostName, $Port, $null, $null)
        if (-not $iar.AsyncWaitHandle.WaitOne($TimeoutMs)) { return $false }
        $client.EndConnect($iar)
        return $true
    } catch {
        return $false
    } finally {
        $client.Close()
    }
}

function Wait-ForPort {
    param([int]$Port, [int]$TimeoutSec)
    $deadline = (Get-Date).AddSeconds($TimeoutSec)
    while ((Get-Date) -lt $deadline) {
        if (Test-TcpPort -Port $Port) { return $true }
        Start-Sleep -Milliseconds 500
    }
    return $false
}

function Get-DetectedSocksPort {
    param([string]$Package)
    $texts = @()
    $ciadpi = Invoke-Adb -Arguments @('exec-out', 'run-as', $Package, 'cat', 'files/ciadpi.log')
    if ($ciadpi.Code -eq 0) { $texts += $ciadpi.Output }
    $logcat = Invoke-Adb -Arguments @('logcat', '-d')
    if ($logcat.Code -eq 0) { $texts += $logcat.Output }

    $port = $null
    foreach ($text in $texts) {
        # AppLog uses "SOCKS5:" or "socks5:"; the header uses lowercase.
        # Match only the address after the label, never the "(default 1080)"
        # parenthetical.
        foreach ($m in [regex]::Matches($text, '(?i)(?:SOCKS5|socks5)\s*:\s*127\.0\.0\.1:(\d{2,5})')) {
            $port = [int]$m.Groups[1].Value
        }
    }
    return $port
}

function Write-Verdict {
    param([hashtable]$Verdict)
    New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
    $path = Join-Path $OutDir 'verdict.json'
    $json = $Verdict | ConvertTo-Json -Depth 10
    [System.IO.File]::WriteAllText($path, $json, $Utf8)
    Write-Host "verdict: $path"
    return $path
}

$startedAt = (Get-Date).ToString('o')
$Adb = 'not_found'
try { $Adb = Resolve-Adb } catch { $Adb = 'not_found' }
$deviceLines = @()
if ($Adb -ne 'not_found') {
    try { $deviceLines = @(Get-DeviceLines) } catch { $deviceLines = @() }
}

if ($DryRun) {
    $verdict = @{
        schema = 1
        stage = 0
        mode = 'dry_run'
        status = 'dry_run'
        reason = 'No device action performed. Harness, probe and verdict path validated.'
        adb = $Adb
        device_attached = ($deviceLines.Count -gt 0)
        devices = $deviceLines
        hosts = $Hosts
        runs = $Runs
        started_at = $startedAt
        finished_at = (Get-Date).ToString('o')
    }
    Write-Verdict -Verdict $verdict | Out-Null
    exit 0
}

if ($deviceLines.Count -eq 0) {
    $blockedStatus = if ($Adb -eq 'not_found') { 'blocked_no_adb' } else { 'blocked_no_device' }
    $verdict = @{
        schema = 1
        stage = 0
        mode = 'adb'
        status = $blockedStatus
        reason = 'adb devices returned no attached device.'
        adb = $Adb
        hosts = $Hosts
        runs = $Runs
        started_at = $startedAt
        finished_at = (Get-Date).ToString('o')
    }
    Write-Verdict -Verdict $verdict | Out-Null
    exit 2
}

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
$deviceLine = ([string]$deviceLines[0]).Trim()
if (-not $Serial -and $deviceLine -match '^(\S+)\s+device\b') { $Serial = $Matches[1] }

if ($Apk) {
    if (-not (Test-Path $Apk)) { throw "APK not found: $Apk" }
    if (-not $SkipInstall) {
        Write-Host "install: $Apk"
        $inst = Invoke-Adb -Arguments @('install', '-r', '-d', $Apk)
        if ($inst.Code -ne 0) { throw "adb install failed: $($inst.Output)" }
    }
}

# VpnService.prepare() consent is normally a dialog. On a debuggable build the
# appops grant lets automation start the service without a human tap.
Invoke-Adb -Arguments @('shell', 'cmd', 'appops', 'set', $Package, 'ACTIVATE_VPN', 'allow') | Out-Null
Invoke-Adb -Arguments @('shell', 'am', 'force-stop', $Package) | Out-Null
Invoke-Adb -Arguments @('shell', 'am', 'start', '-n', "$Package/com.zapret.byedpi.MainActivity", '--ez', 'zapret_start_vpn', 'true') | Out-Null

# The app may choose a dynamic SOCKS port when 1080 is occupied (the field
# log shows 44283). Wait for the app to log the actual listener, then forward
# that port. An explicit -DeviceSocksPort or -NoAutoPort disables detection.
$port = $DeviceSocksPort
$portSource = if ($DeviceSocksPort -gt 0) { 'requested' } else { 'pending' }
if (-not $NoAutoPort -and $DeviceSocksPort -le 0) {
    $deadline = (Get-Date).AddSeconds([Math]::Min($TimeoutSec, 45))
    while ((Get-Date) -lt $deadline) {
        Start-Sleep -Seconds 1
        $detected = Get-DetectedSocksPort -Package $Package
        if ($detected -and $detected -gt 0) {
            $port = $detected
            $portSource = 'detected_applog'
            break
        }
    }
}
if ($port -le 0) {
    # No silent 1080 fallback: a wrong port would look like a service failure.
    $verdict = @{
        schema = 1
        stage = 0
        mode = 'adb'
        status = 'failed_no_socks_port'
        reason = 'AppLog did not expose SOCKS5: 127.0.0.1:<port>; no explicit -DeviceSocksPort was supplied.'
        adb = $Adb
        device = @{ serial = $Serial }
        port_source = $portSource
        hosts = $Hosts
        runs = $Runs
        started_at = $startedAt
        finished_at = (Get-Date).ToString('o')
    }
    Write-Verdict -Verdict $verdict | Out-Null
    exit 2
}
$DeviceSocksPort = $port

try {
    Invoke-Adb -Arguments @('forward', '--remove', "tcp:$DeviceSocksPort") | Out-Null
} catch {
    # Removing a non-existent forward is not an error.
}
$forward = Invoke-Adb -Arguments @('forward', "tcp:$DeviceSocksPort", "tcp:$DeviceSocksPort")
if ($forward.Code -ne 0) { throw "adb forward failed: $($forward.Output)" }

$portReady = Wait-ForPort -Port $DeviceSocksPort -TimeoutSec ([Math]::Min($TimeoutSec, 60))
$model = (Invoke-Adb -Arguments @('shell', 'getprop', 'ro.product.model')).Output
$android = (Invoke-Adb -Arguments @('shell', 'getprop', 'ro.build.version.release')).Output
$packageDump = (Invoke-Adb -Arguments @('shell', 'dumpsys', 'package', $Package)).Output
$versionMatch = [regex]::Match($packageDump, 'versionName=([^\s]+)')
$versionName = if ($versionMatch.Success) { $versionMatch.Groups[1].Value.Trim() } else { 'unknown' }

$probeOut = Join-Path $OutDir 'probe.json'
$probeArgs = @(
    (Join-Path $PSScriptRoot 'socks_probe.py'),
    '--proxy-port', "$DeviceSocksPort",
    '--hosts', $Hosts,
    '--runs', "$Runs",
    '--out', $probeOut,
    '--label', 'ciadpi-adb'
)
if ($portReady) {
    & python @probeArgs
    $probeCode = $LASTEXITCODE
} else {
    $probeCode = 3
}

$restart = @{ triggered = $false; note = 'not requested'; downtime_ms = $null }
if ($TestRestart -and $portReady) {
    $restartProbe = Join-Path $OutDir 'restart_monitor.json'
    $downloadProbe = Join-Path $OutDir 'restart_download.json'
    $restartArgs = @(
        (Join-Path $PSScriptRoot 'socks_probe.py'),
        '--proxy-port', "$DeviceSocksPort",
        '--monitor-duration', '12',
        '--monitor-interval-ms', '10',
        '--monitor-host', ($Hosts -split ',')[0].Trim(),
        '--out', $restartProbe,
        '--label', 'restart-window'
    )
    $downloadArgs = @(
        (Join-Path $PSScriptRoot 'restart_download_probe.py'),
        '--proxy-port', "$DeviceSocksPort",
        '--host', 'speed.cloudflare.com',
        '--path', '/__down?bytes=5000000',
        '--duration', '12',
        '--out', $downloadProbe
    )
    $monitorJob = Start-Process -FilePath python -ArgumentList $restartArgs -PassThru -WindowStyle Hidden
    $downloadJob = Start-Process -FilePath python -ArgumentList $downloadArgs -PassThru -WindowStyle Hidden
    Start-Sleep -Seconds 2
    $restartTriggeredAt = (Get-Date).ToString('o')
    Invoke-Adb -Arguments @('shell', 'am', 'startservice', '-n', "$Package/com.zapret.byedpi.service.ZapretVpnService", '-a', "$Package.action.RESTART") | Out-Null
    $monitorJob.WaitForExit(120000) | Out-Null
    $downloadJob.WaitForExit(120000) | Out-Null
    $monitor = $null
    if (Test-Path $restartProbe) {
        $monitor = (Get-Content $restartProbe -Raw | ConvertFrom-Json).monitor
    }
    $download = $null
    if (Test-Path $downloadProbe) {
        $download = Get-Content $downloadProbe -Raw | ConvertFrom-Json
    }
    $downtimeMs = $null
    $failures = $null
    $sampleCount = $null
    $outcomes = $null
    if ($monitor) {
        $downtimeMs = $monitor.downtime_ms
        $failures = $monitor.failures
        $sampleCount = $monitor.samples_total
        $outcomes = $monitor.outcomes
    }
    $downloadBytes = $null
    $downloadChunks = $null
    $downloadMaxGap = $null
    $downloadStalled = $null
    if ($download) {
        $downloadBytes = $download.bytes_total
        $downloadChunks = $download.chunks
        $downloadMaxGap = $download.max_gap_ms
        $downloadStalled = $download.stalled_after_ms
    }
    $restart = @{
        triggered = $true
        triggered_at = $restartTriggeredAt
        probe = $restartProbe
        download_probe = $downloadProbe
        downtime_ms = $downtimeMs
        failures = $failures
        samples = $sampleCount
        outcomes = $outcomes
        download_bytes = $downloadBytes
        download_chunks = $downloadChunks
        download_max_gap_ms = $downloadMaxGap
        download_stalled_after_ms = $downloadStalled
        note = 'ACTION_RESTART sent while the 10 ms listener monitor AND continuous download were running'
    }
}

$logcatPath = Join-Path $OutDir 'logcat.txt'
$logcat = Invoke-Adb -Arguments @('logcat', '-d', '-v', 'time')
[System.IO.File]::WriteAllText($logcatPath, $logcat.Output, $Utf8)

$ciadpiPath = Join-Path $OutDir 'ciadpi.log'
$ciadpi = Invoke-Adb -Arguments @('exec-out', 'run-as', $Package, 'cat', 'files/ciadpi.log')
[System.IO.File]::WriteAllText($ciadpiPath, $ciadpi.Output, $Utf8)

$hevPath = Join-Path $OutDir 'hev.log'
$hev = Invoke-Adb -Arguments @('exec-out', 'run-as', $Package, 'cat', 'files/hev.log')
[System.IO.File]::WriteAllText($hevPath, $hev.Output, $Utf8)

$probe = $null
if (Test-Path $probeOut) { $probe = Get-Content $probeOut -Raw | ConvertFrom-Json }
$allAttempts = 0
$allSuccess = 0
$allTransport = 0
if ($probe) {
    foreach ($r in $probe.results) {
        $allAttempts += @($r.attempts).Count
        $allSuccess += [int]$r.successes
        $allTransport += [int]$r.transport_successes
    }
}

$status = if (-not $portReady) { 'failed_no_socks' } elseif ($probeCode -ne 0) { 'failed_probe' } else { 'ok' }
$verdict = @{
    schema = 1
    stage = 0
    mode = 'adb'
    status = $status
    device = @{ serial = $Serial; model = $model.Trim(); android = $android.Trim() }
    app = @{ package = $Package; version = $versionName }
    proxy_port = $DeviceSocksPort
    port_source = $portSource
    port_ready = $portReady
    hosts = $Hosts
    runs = $Runs
    atyp = if ($probe) { $probe.atyp } else { $null }
    control_host = if ($probe) { $probe.control_host } else { $null }
    control = if ($probe) { $probe.control } else { $null }
    probe_file = $probeOut
    probe_exit = $probeCode
    attempts = $allAttempts
    successes = $allSuccess
    transport_successes = $allTransport
    success_rate = if ($allAttempts -gt 0) { [Math]::Round($allSuccess / $allAttempts, 4) } else { $null }
    transport_success_rate = if ($allAttempts -gt 0) { [Math]::Round($allTransport / $allAttempts, 4) } else { $null }
    logcat_file = $logcatPath
    ciadpi_log_file = $ciadpiPath
    hev_log_file = $hevPath
    restart = $restart
    started_at = $startedAt
    finished_at = (Get-Date).ToString('o')
}
Write-Verdict -Verdict $verdict | Out-Null
if ($status -eq 'ok') { exit 0 } else { exit 1 }
