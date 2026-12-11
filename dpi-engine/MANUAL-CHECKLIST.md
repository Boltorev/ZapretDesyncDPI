# Manual checklist per stage

Automation is not a substitute for the one required manual button run.

## Before the run

- [ ] Device attached, USB debugging authorized, `adb devices -l` shows `device`.
- [ ] Debuggable APK installed (`adb install -r -d ...`).
- [ ] No other VPN is active.
- [ ] Wi-Fi or cellular state recorded (SSID/operator not required; network type and
      public ASN are enough).
- [ ] `appops set com.zapret.byedpi ACTIVATE_VPN allow` is acceptable for metrics.
      It is not a release behavior.

## Manual button run (once per stage)

- [ ] Open the app.
- [ ] Press the main button **by hand**.
- [ ] Confirm the UI reaches the running state.
- [ ] Open one known-good site and one known-bad host in a browser.
- [ ] Record the local time and the network type.
- [ ] Do **not** change the strategy manually during this run.

## Instrumented run

- [ ] `powershell -File tools/adb_harness.ps1 -Apk <apk> -Runs 3 -TestRestart ...`
- [ ] Harness reports the detected SOCKS port (`port_source=detected_applog`).
- [ ] `probe.json` contains `t_socks_connect_ms`, `t_dns_ms`,
      `t_tls_first_byte_ms`, `t_first_app_byte_ms`.
- [ ] `restart_monitor.json` contains `downtime_ms` and at least 100 samples.
- [ ] `verdict.json` status is `ok`.
- [ ] The active download survives a strategy switch (Stage 2 criterion); this is
      not claimed by the Stage-0 harness.

## Release hygiene

- [ ] Debug-only intents (`zapret_start_vpn`, `zapret_autopilot`) are not part of
      a release build.
- [ ] No APK, log, token, or signing material is committed.
- [ ] Nothing is pushed to GitHub without explicit approval.
