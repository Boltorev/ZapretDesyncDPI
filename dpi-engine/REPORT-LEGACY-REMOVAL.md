# Legacy ciadpi removal — final report

**Status: DONE.**

The app has one production path:

```
App -> VpnService (TUN) -> hev-socks5-tunnel -> native Rust engine (SOCKS5)
    -> target
```

## Removed

Files/directories:

- `app/src/main/cpp/byedpi/` (vendored ciadpi sources);
- `app/src/main/cpp/CMakeLists.txt`;
- `app/src/main/java/.../service/ByeDpiProcess.kt`;
- `service/AutopilotEngine.kt`, `AutopilotEvaluator.kt`, `AutopilotRuntime.kt`,
  `AutopilotSynthesizer.kt`, `ServiceMatrix.kt`, `TrafficProfiler.kt`,
  `StaleProcesses.kt`, `ProtectServer.kt`;
- `ui/AutopilotActivity.kt` and `res/layout/activity_autopilot.xml`.

Build:

- removed `buildByeDpiExecutable`, `byedpiJniLibs`, all `libbyedpi.so`
  packaging/link tasks.

Code:

- `ZapretVpnService`: removed `byeDpi`, `startEngineBlocking`,
  `restartByeDpi`, `rotateStrategy`, AutoRotator, `ProtectServer`,
  `ciadpi-protect.sock`, engine switch and legacy fallback;
- `startTunnel()` now always calls `startNativeTunnel()`;
- `EngineConfig`: removed `byedpiArgs`/`argsPreview` and ciadpi-specific
  process argument generation;
- `LogExporter`: removed ciadpi strategy args, `ciadpi.log`,
  `ciadpi-protect.sock`; hev log retained.

UI:

- removed Autopilot entry/card and `AutopilotActivity` from manifest;
- one-button VPN UX retained.

## Kept

- `libhev-socks5-tunnel.so` and `libhevbridge.so` in APK;
- native `libdpi_jni.so`;
- per-app rules, Telegram proxy, Supercell DNS, native settings.

## APK check

```
lib/arm64-v8a/libdpi_jni.so
lib/arm64-v8a/libhev-socks5-tunnel.so
lib/arm64-v8a/libhevbridge.so
lib/arm64-v8a/libjnidispatch.so
lib/arm64-v8a/libtgwsproxy.so
...
has_libbyedpi False
has_hev True
```

## Smoke

TCP:

```
control api.x.com: ok
pbs.twimg.com: 4/4 ok, t_socks=138.64ms t_tls=282.69ms t_app=522.81ms
```

QUIC/YouTube:

```
MediaCodec video-debug-dec Render: 147, Drop: 21
ClientName: com.google.android.youtube
```

No `ciadpi`/`libbyedpi` process or log tag:

```
ciadpi_hits=0
ps: only com.zapret.byedpi
```

## Tests

- `./gradlew assembleDebug` — SUCCESS.
- `./gradlew testDebugUnitTest` — SUCCESS.
- `cargo test -p dpi-core` — 83 passed, 0 failed.
- `./gradlew testDebugUnitTest` — SUCCESS.
- `cargo test -p dpi-sim` — 39 passed, 0 failed.

## Docs

- `ARCHITECTURE.md` — current native+hev path.
- `STATE.md` — Stage 3 CLOSED, Stage 4 DEFERRED, ciadpi REMOVED.
- `DECISIONS.md` — ADR-0014 removal rationale.
- `THIRD_PARTY_NOTICES.md` — ciadpi notice removed.

Repository: `ZapretByeDPI` live-probe.
