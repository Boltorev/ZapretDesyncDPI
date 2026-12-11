# Full local execution of the CI workflow steps (GitHub runner is not attached).
# Produces reports/ci-run.txt and fails on the first non-zero step.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$report = Join-Path $root 'reports\ci-run.txt'
"" | Set-Content $report -Encoding utf8
$failed = $false

function Step([string]$name, [string]$command) {
    Add-Content $report "`n=== $name ===" -Encoding utf8
    cmd /c "$command >> `"$report`" 2>&1"
    $code = $LASTEXITCODE
    Add-Content $report "exit=$code" -Encoding utf8
    if ($code -ne 0) { $script:failed = $true }
}

Push-Location $root
Step 'fmt' 'cargo fmt --check'
Step 'clippy' 'cargo clippy --workspace --all-targets -- -D warnings'
Step 'test' 'cargo test --workspace --all-targets'
Step 'simulator matrix' 'cargo run --quiet -p dpi-sim -- run-all crates/dpi-sim/scenarios --json reports/verdict.json'
Step 'python syntax' 'python -m py_compile tools/socks_probe.py tools/baseline_from_logs.py tools/restart_download_probe.py tools/extract_quic_initial.py tools/aggregate_live.py tools/extract_quic_flights.py'
Step 'text evidence' 'python tools/fix_text_hygiene.py --fix && python tools/fix_text_hygiene.py'
Step 'json evidence' 'python tools/check_json_reports.py reports crates/dpi-sim/fixtures'
Step 'harness dry-run' 'powershell -NoProfile -ExecutionPolicy Bypass -File tools/adb_harness.ps1 -DryRun -OutDir reports/ci-dry-run'
Pop-Location

# PowerShell 5.1 Add-Content writes a BOM; normalize the report once.
$text = Get-Content $report -Raw
[IO.File]::WriteAllText($report, $text, [Text.UTF8Encoding]::new($false))

if ($failed) {
    Write-Error "CI failed; see $report"
    exit 1
}
Write-Host "CI run OK: $report"
